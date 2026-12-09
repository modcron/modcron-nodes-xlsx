// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.engine.Engine;
import com.modcron.engine.EngineBuilder;
import com.modcron.engine.configuration.Connection;
import com.modcron.engine.configuration.Flow;
import com.modcron.engine.configuration.Node;
import com.modcron.engine.configuration.StreamConnection;
import com.modcron.engine.spi.FileAreas;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NoConfig;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.StreamInfo;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/** A real engine with a file area, a trigger the test fires, a node that streams a file, and a sink. */
final class Flows implements AutoCloseable {
  static final JsonMapper JSON = JsonMapper.builder().build();

  @NodeType(id = "xlsx-test-start", name = "Start", category = "triggers")
  public static class Start implements TriggerNode<NoConfig> {
    static final AtomicReference<TriggerHost<NoConfig>> HOST = new AtomicReference<>();

    @Override
    public void start(TriggerHost<NoConfig> host) {
      HOST.set(host);
    }
  }

  /** Counts what reaches it by its key and keeps the first {@code keep} messages. */
  @NodeType(id = "xlsx-test-sink", name = "Sink")
  public static class Sink implements ProcessNode<Sink.Config> {
    static final Map<String, LinkedBlockingQueue<Message>> GOT = new ConcurrentHashMap<>();
    static final Map<String, AtomicLong> COUNTED = new ConcurrentHashMap<>();
    static final Map<String, AtomicLong> LAST_NUMBER = new ConcurrentHashMap<>();

    public record Config(@Field String key, @Field Integer keep) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      Config c = host.config();
      long n = COUNTED.computeIfAbsent(c.key(), k -> new AtomicLong()).incrementAndGet();
      var number = in.payload() == null ? null : in.payload().get("number");
      if (number != null) LAST_NUMBER.computeIfAbsent(c.key(), k -> new AtomicLong()).set(number.asLong());
      if (c.keep() == null || n <= c.keep()) GOT.computeIfAbsent(c.key(), k -> new LinkedBlockingQueue<>()).add(in);
      return Outputs.none();
    }
  }

  /** What File Read does with Read as: stream, for this test: streams the file named in payload.file, from the area. */
  @NodeType(id = "xlsx-test-feed", name = "Feed", outputs = {}, streamOutputs = {"stream"})
  public static class Feed implements ProcessNode<NoConfig> {
    static volatile long failAfter = -1;

    @Override
    public Outputs onMessage(Message in, NodeHost<NoConfig> host) throws NodeError {
      var f = host.files().file(in.payload().get("file").asString());
      long size = f.size();
      long stop = failAfter;
      return Outputs.none()
          .andStream(
              "stream",
              in,
              new StreamInfo(in.payload().get("file").asString(), "application/octet-stream", size),
              out -> {
                try (InputStream s = f.read()) {
                  byte[] b = new byte[64 * 1024];
                  long sent = 0;
                  for (int n; (n = s.read(b)) > 0; ) {
                    out.write(b, 0, n);
                    sent += n;
                    if (stop >= 0 && sent >= stop) throw new NodeError("the test fails this stream");
                  }
                }
              });
    }
  }

  final Engine engine;
  final List<Node> nodes = new ArrayList<>();
  final List<Connection> wires = new ArrayList<>();
  final List<StreamConnection> pipes = new ArrayList<>();

  Flows(Path area, Path pluginData, Consumer<EngineBuilder> more) {
    Sink.GOT.clear();
    Sink.COUNTED.clear();
    Sink.LAST_NUMBER.clear();
    Start.HOST.set(null);
    Feed.failAfter = -1;
    EngineBuilder b =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(Start.class, Sink.class, Feed.class, XlsxRead.class, XlsxWrite.class)
            .fileAreas(new FileAreas(List.of(new FileAreas.Area("files", area, Set.of())), p -> 0))
            .pluginData(pluginData);
    if (more != null) more.accept(b);
    engine = b.build();
    engine.start();
    node("start", "xlsx-test-start", Map.of());
  }

  Flows node(String id, String type, Object config) {
    nodes.add(new Node(id, null, id, type, JSON.valueToTree(config), null, null));
    return this;
  }

  Flows sink(String id) {
    return node(id, "xlsx-test-sink", Map.of("key", id));
  }

  Flows sink(String id, int keep) {
    return node(id, "xlsx-test-sink", Map.of("key", id, "keep", keep));
  }

  Flows wire(String from, String output, String to) {
    wires.add(new Connection(from + "-" + output + "-" + to, new Connection.From(from, output), new Connection.To(to)));
    return this;
  }

  Flows pipe(String from, String output, String to, String input) {
    pipes.add(new StreamConnection(from + "-" + output + "-" + to, new StreamConnection.From(from, output), new StreamConnection.To(to, input), null));
    return this;
  }

  Flow flow() {
    return new Flow("f", "default", "f", "", nodes, wires, List.of(), List.of(), null, null, pipes);
  }

  void deploy() throws Exception {
    engine.configure().putFlow(flow());
    var errors = engine.configure().check().problems().stream().filter(p -> p.severity().name().equals("ERROR")).toList();
    if (!errors.isEmpty()) throw new AssertionError(errors.toString());
    engine.configure().deploy("test");
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (Start.HOST.get() == null && System.nanoTime() < end) Thread.sleep(10);
  }

  void fire(Object payload) {
    Start.HOST.get().emit("out", Start.HOST.get().newMessage(JSON.valueToTree(payload)));
  }

  static long count(String key) {
    return Sink.COUNTED.computeIfAbsent(key, k -> new AtomicLong()).get();
  }

  static void awaitCount(String key, long n, Duration within) throws InterruptedException {
    long end = System.nanoTime() + within.toNanos();
    while (count(key) < n) {
      if (System.nanoTime() > end) throw new AssertionError(key + ": " + count(key) + " of " + n + " within " + within);
      Thread.sleep(10);
    }
  }

  static List<Message> all(String key) {
    return new ArrayList<>(Sink.GOT.computeIfAbsent(key, k -> new LinkedBlockingQueue<>()));
  }

  @Override
  public void close() {
    engine.close();
  }
}

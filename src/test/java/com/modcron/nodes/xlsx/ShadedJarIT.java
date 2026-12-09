// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.configuration.Connection;
import com.modcron.engine.configuration.Flow;
import com.modcron.engine.configuration.Node;
import com.modcron.node.Message;
import com.modcron.node.NoConfig;
import com.modcron.node.Field;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The built plugin jar, as a server gets it: its libraries relocated, with their service files, its licences in it, and
 * loaded from a plugin folder into an engine, where it writes a workbook and reads it back. Then replaced: the old
 * version's class loader is collected.
 */
class ShadedJarIT {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String NAME = "modcron-nodes-xlsx.jar";

  @NodeType(id = "it-start", name = "Start", category = "triggers")
  public static class Start implements TriggerNode<NoConfig> {
    static final AtomicReference<TriggerHost<NoConfig>> HOST = new AtomicReference<>();

    @Override
    public void start(TriggerHost<NoConfig> host) {
      HOST.set(host);
    }
  }

  @NodeType(id = "it-sink", name = "Sink")
  public static class Sink implements ProcessNode<Sink.Config> {
    static final LinkedBlockingQueue<Message> GOT = new LinkedBlockingQueue<>();

    public record Config(@Field String key) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      GOT.add(in);
      return Outputs.none();
    }
  }

  static Path jar() {
    Path jar = Path.of(System.getProperty("plugin.jar"));
    assertThat(jar).exists();
    return jar;
  }

  @Test
  void theLibrariesAreRelocatedWithTheirServiceFilesAndTheLicencesAreIn() throws Exception {
    try (JarFile j = new JarFile(jar().toFile())) {
      List<String> names = j.stream().map(ZipEntry::getName).toList();
      assertThat(names).noneMatch(n -> n.startsWith("org/dhatim/") || n.startsWith("org/apache/") || n.startsWith("com/fasterxml/") || n.startsWith("org/codehaus/") || n.startsWith("com/github/"));
      assertThat(names).contains(
          "com/modcron/xlsx/shaded/fastexcel/reader/ReadableWorkbook.class",
          "com/modcron/xlsx/shaded/fastexcel/Workbook.class",
          "com/modcron/xlsx/shaded/aalto/stax/InputFactoryImpl.class",
          "com/modcron/xlsx/shaded/commons/compress/archivers/zip/ZipFile.class");
      assertThat(names).noneMatch(n -> n.endsWith("module-info.class") || n.startsWith("META-INF/versions/"));
      assertThat(text(j, "META-INF/services/javax.xml.stream.XMLInputFactory").strip()).isEqualTo("com.modcron.xlsx.shaded.aalto.stax.InputFactoryImpl");
      assertThat(names).contains("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/LICENSES/Apache-2.0.txt", "META-INF/LICENSES/stax2-api-BSD-2-Clause.txt", "META-INF/modcron/node-types", "META-INF/modcron/node-api-version");
      assertThat(text(j, "META-INF/LICENSE")).contains("Version 2.0");
      assertThat(text(j, "META-INF/NOTICE")).contains("Copyright 2026 Luumo Factory Limited").contains("fastexcel").contains("Copyright 2002-2025 The Apache Software Foundation").contains("Copyright 2001-2025 The Apache Software Foundation");
      assertThat(j.getManifest().getMainAttributes().getValue("Modcron-Plugin-Id")).isEqualTo("modcron-nodes-xlsx");
      assertThat(j.getManifest().getMainAttributes().getValue("Modcron-Node-API-Version")).isNull();
    }
  }

  static String text(JarFile j, String name) throws Exception {
    ZipEntry e = j.getEntry(name);
    assertThat(e).as(name).isNotNull();
    return new String(j.getInputStream(e).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
  }

  static Engine engine(Path plugins, Path data) {
    return Engine.builder().classPathNodeTypes(false).pluginFolder(plugins).pluginData(data).nodeTypes(Start.class, Sink.class).build();
  }

  static Node node(String id, String type, Object config) {
    return new Node(id, null, id, type, JSON.valueToTree(config), null, null);
  }

  static Message ask(Engine engine) throws Exception {
    Sink.GOT.clear();
    var host = Start.HOST.get();
    host.emit("out", host.newMessage(JSON.readTree("[{\"id\":1,\"day\":\"2026-12-09\",\"v\":2.5},{\"id\":2,\"day\":\"2026-12-10\",\"v\":null}]")));
    Message m = Sink.GOT.poll(30, TimeUnit.SECONDS);
    assertThat(m).as("nothing arrived").isNotNull();
    return m;
  }

  @Test
  void itWritesAndReadsFromAPluginFolderAndAReplacedVersionIsCollected() throws Exception {
    Path plugins = Files.createTempDirectory("plugins");
    Path data = Files.createTempDirectory("data");
    Files.copy(jar(), plugins.resolve(NAME));
    Engine engine = engine(plugins, data);
    engine.start();
    try {
      assertThat(engine.plugins().list()).extracting(p -> p.name()).contains(NAME);
      List<Node> nodes = List.of(
          node("start", "it-start", Map.of()),
          node("write", "xlsx-write", Map.of("sheet", "Orders")),
          node("read", "xlsx-read", Map.of("sendAs", "table")),
          node("sink", "it-sink", Map.of("key", "k")));
      List<Connection> wires = List.of(
          new Connection("a", new Connection.From("start", "out"), new Connection.To("write")),
          new Connection("b", new Connection.From("write", "out"), new Connection.To("read")),
          new Connection("c", new Connection.From("read", "out"), new Connection.To("sink")));
      String ns = engine.configure().draft().configuration().namespaces().getFirst().id();
      engine.configure().putFlow(new Flow("f", ns, "f", "", nodes, wires, List.of()));
      engine.configure().deploy("it");
      long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (Start.HOST.get() == null && System.nanoTime() < end) Thread.sleep(10);
      assertThat(ask(engine).payload().toString()).isEqualTo("{\"sheet\":\"Orders\",\"headers\":[\"id\",\"day\",\"v\"],\"rows\":[{\"id\":1,\"day\":\"2026-12-09\",\"v\":2.5},{\"id\":2,\"day\":\"2026-12-10\",\"v\":null}],\"count\":2,\"cells\":8,\"skipped\":0}");
      WeakReference<ClassLoader> old = new WeakReference<>(loader(engine));

      Path upgrade = Files.createTempDirectory("upgrade").resolve(NAME);
      Files.copy(jar(), upgrade);
      engine.plugins().install("it", upgrade);
      end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      assertThat(ask(engine).payload().get("count").asInt()).isEqualTo(2);
      assertThat(loader(engine)).isNotSameAs(old.get());
      for (int i = 0; i < 120 && old.get() != null; i++) {
        System.gc();
        Thread.sleep(250);
      }
      assertThat(old.get()).as("the replaced version's class loader is collected").isNull();
    } finally {
      engine.shutdown(Duration.ofSeconds(5));
    }
  }

  static ClassLoader loader(Engine engine) throws Exception {
    Object plugins = engine.plugins();
    java.lang.reflect.Field coreField = plugins.getClass().getDeclaredField("core");
    coreField.setAccessible(true);
    Object core = coreField.get(plugins);
    java.lang.reflect.Field registryField = core.getClass().getDeclaredField("registry");
    registryField.setAccessible(true);
    Object registry = registryField.get(core);
    java.lang.reflect.Method plugin = registry.getClass().getDeclaredMethod("plugin", String.class);
    plugin.setAccessible(true);
    Object p = plugin.invoke(registry, NAME);
    java.lang.reflect.Method loader = p.getClass().getDeclaredMethod("loader");
    loader.setAccessible(true);
    return (ClassLoader) loader.invoke(p);
  }
}

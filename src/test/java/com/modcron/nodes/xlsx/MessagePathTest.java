// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.Message;
import com.modcron.node.NodeError;
import java.lang.reflect.Proxy;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.JsonNodeFactory;

/** Which values from a message a file setting takes: a name in its folder, never a way out of it. */
class MessagePathTest {
  /** A message with this value; the variable and the secret "up" are "..", set by the server's operator. */
  static Message message(String value) {
    var payload = JsonNodeFactory.instance.objectNode().put("v", value);
    var variables = JsonNodeFactory.instance.objectNode().put("up", "..");
    return (Message)
        Proxy.newProxyInstance(
            MessagePathTest.class.getClassLoader(),
            new Class<?>[] {Message.class},
            (p, method, a) ->
                switch (method.getName()) {
                  case "payload" -> payload;
                  case "namespaceVariables" -> variables;
                  case "secretValue" -> a[0].equals("up") ? ".." : null;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }

  @ParameterizedTest(name = "{0} with {1}")
  @CsvSource({
    "files:out/{{payload.v}}, ../b.csv",
    "files:out/{{payload.v}}/a.csv, ..",
    "files:out/{{payload.v}}, a/../../b.csv",
    "files:out/{{payload.v}}, ..\\b.csv",
    "files:{{payload.v}}, ../b.csv",
    "files:.{{payload.v}}, ./b.csv",
    "' files:{{payload.v}}', ../b.csv",
    "files:{{payload.v}}, ..",
    "{{payload.v}}, files:../b.csv",
    "{{payload.v}}, files:in/../b.csv",
    "/mnt/out/{{payload.v}}, ../b.csv",
    "files:out/.{{payload.v}}/a.csv, .",
    "files:out/{{payload.v}}./a.csv, .",
    "files:out/{{{payload.v}}}, ../b.csv",
    "files:out/{{payload.v}}, '.. '",
    "' {{payload.v}}', ' ../b.csv'",
    "files:out/{{payload.v}}{{payload.v}}, .",
    "files:out/.{{payload.v}}., ''",
  })
  void aValueThatBringsDotsIsRefused(String setting, String value) {
    assertThatThrownBy(() -> MessagePath.check("File", setting, message(value)))
        .isInstanceOf(NodeError.class)
        .hasMessageStartingWith("File is refused: the value of {{")
        .hasMessageContaining("brings a \"..\" into the path");
  }

  @ParameterizedTest(name = "{0} with {1}")
  @CsvSource({
    "files:out/../in/{{payload.v}}, b.csv",
    "files:out/{{payload.v}}/../a.csv, b",
    "files:out/{{payload.v}}, ..b.csv",
    "files:out/{{payload.v}}, b..csv",
    "files:out/{{payload.v}}, ...",
    "files:out/{{payload.v}}, b/c.csv",
    "{{payload.v}}, files:in/b.csv",
    "files:a:{{payload.v}}, ../b.csv",
    "files:out/{{payload.v}}, //host/b.csv",
    "files:out/{{payload.v}}, C:/b.csv",
    "files:out/{{payload.v}}/a.csv, ''",
    "files:out/a{{payload.v}}, ''",
    "files:out/\\{{{{payload.v}}, ''", // a file called {{, typed by the author
    "files:out/a{{payload.v}}, /",
    "files:out/{{payload.v}}, ' '",
    "'files: {{payload.v}}', ../b.csv",
    "files:{{payload.v}}, ' ../b.csv'",
    "files:out/{{payload.v}}/, b",
    "files:out/{{vars.up}}/{{payload.v}}, b.csv",
    "files:out/{{secrets.up}}/{{payload.v}}, b.csv",
  })
  void whatTheAuthorOrTheOperatorSetAndPlainNamesAreTaken(String setting, String value) {
    assertThatCode(() -> MessagePath.check("File", setting, message(value))).doesNotThrowAnyException();
  }

  /** With an empty name, files:out/{{name}} named out itself. */
  @ParameterizedTest(name = "{0} with {1}")
  @CsvSource({
    "files:out/{{payload.v}}, ''",
    "files:out/{{payload.v}}, .",
    "files:out/{{payload.v}}, ./",
    "files:out/{{payload.v}}/, ''",
    "files:{{payload.v}}, ''",
    "/mnt/out/{{payload.v}}, ''",
  })
  void aValueThatLeavesTheEndEmptyIsRefused(String setting, String value) {
    assertThatThrownBy(() -> MessagePath.check("File", setting, message(value)))
        .isInstanceOf(NodeError.class)
        .hasMessageStartingWith("File is refused: the value of {{payload.v}} ")
        .hasMessageContaining("leaves the end of the path empty");
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(strings = {"", "  "})
  void aPathThatIsEmptyOnceFilledInIsRefused(String value) {
    assertThatThrownBy(() -> MessagePath.check("File", "{{payload.v}}", message(value)))
        .isInstanceOf(NodeError.class)
        .hasMessage("File is empty once the message is filled in.");
  }
}

/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devfile;

import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;
import wtf.metio.ilo.devfile.DevfileYaml.Component;
import wtf.metio.ilo.devfile.DevfileYaml.Container;
import wtf.metio.ilo.devfile.DevfileYaml.Dockerfile;
import wtf.metio.ilo.devfile.DevfileYaml.Env;
import wtf.metio.ilo.devfile.DevfileYaml.Image;
import wtf.metio.ilo.errors.DevfileYamlMissingException;
import wtf.metio.ilo.errors.DevfileYamlParsingException;
import wtf.metio.ilo.errors.RuntimeIOException;
import wtf.metio.ilo.utils.Streams;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class DevfileYamlParser {

  private static final YAMLMapper YAML = YAMLMapper.builder().build();

  static Path findDevfile(final Path baseDirectory, final List<String> locations) {
    return Streams.findFirst(baseDirectory, locations).orElseThrow(DevfileYamlMissingException::new);
  }

  static DevfileYaml parseDevfile(final Path devfile) {
    try {
      return toDevfile(YAML.readTree(devfile.toFile()));
    } catch (final JacksonIOException exception) {
      throw new RuntimeIOException(exception.getCause());
    } catch (final JacksonException exception) {
      throw new DevfileYamlParsingException(exception);
    }
  }

  // Reads the model straight out of the parsed YAML tree by field name. Walking the tree keeps the
  // mapping reflection-free, so the native image needs no per-class metadata for these types.
  static DevfileYaml toDevfile(final JsonNode root) {
    final var components = new ArrayList<Component>();
    for (final var component : root.path("components")) {
      components.add(component(component));
    }
    return new DevfileYaml(components);
  }

  private static Component component(final JsonNode node) {
    return new Component(text(node, "name"), container(node.path("container")), image(node.path("image")));
  }

  private static Container container(final JsonNode node) {
    return new Container(
        text(node, "image"),
        // The devfile spec defaults mountSources to true, so an absent field mounts the project sources.
        node.path("mountSources").booleanValue(true),
        text(node, "sourceMapping"),
        strings(node.path("command")),
        strings(node.path("args")),
        envs(node.path("env")));
  }

  private static Image image(final JsonNode node) {
    return new Image(text(node, "imageName"), dockerfile(node.path("dockerfile")));
  }

  private static Dockerfile dockerfile(final JsonNode node) {
    return new Dockerfile(text(node, "uri"), text(node, "buildContext"), strings(node.path("args")));
  }

  private static List<Env> envs(final JsonNode node) {
    final var envs = new ArrayList<Env>();
    for (final var env : node) {
      // A number or boolean is kept as the parser renders it (1.50 becomes 1.5, 1e3 becomes 1000.0), so a
      // value that must stay verbatim has to be quoted. A null, missing, object, or array value stays
      // null and is reported as having no value.
      envs.add(new Env(text(env, "name"), env.path("value").asString(null)));
    }
    return envs;
  }

  private static List<String> strings(final JsonNode node) {
    final var values = new ArrayList<String>();
    for (final var value : node) {
      // A non-string scalar (e.g. a number in a command array) is coerced to its text rather than
      // becoming a null token; an explicit null element is dropped rather than rendered as "null".
      if (!value.isNull()) {
        values.add(value.asString());
      }
    }
    return values;
  }

  // Returns null for a missing, null, or non-string field, so an absent value and an explicit null
  // are indistinguishable to callers.
  private static String text(final JsonNode node, final String field) {
    return node.path(field).stringValue(null);
  }

  private DevfileYamlParser() {
    // utility class
  }

}

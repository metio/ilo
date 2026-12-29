/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.errors;

public final class DevfileYamlParsingException extends BusinessException {

  public DevfileYamlParsingException(final Throwable cause) {
    super(109, cause, "The devfile YAML file could not be parsed. Make sure it contains valid YAML.");
  }

}

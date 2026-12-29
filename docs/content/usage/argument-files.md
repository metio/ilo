---
title: Argument Files
date: 2020-04-13
menu:
  main:
    parent: usage
    identifier: usage_arg_files
categories:
- usage
tags:
- argument files
---

In order to share the same options/commands across your team, `ilo` supports argument files which contain the options for your project, e.g. which image you are using. Argument files are just plain text files and both name and location can be chosen at will. In order to use an argument file, you have to add **@** in front of the file name: `ilo @file-name`.

```console
# write argument file
$ cat some/folder/your-arguments
shell
docker.io/library/node:latest
/bin/bash

# use argument file
$ ilo @some/folder/your-arguments
```

The argument file in the above example specified all commands and options on a new line, however you could write them all in a single line (or a mixture of both) as well:

```console
# write argument file
$ cat some/other/your-arguments
shell docker.io/library/node:latest /bin/bash

# write argument file
$ cat some/more/of/your-arguments
shell
docker.io/library/node:latest /bin/bash

# use argument file
$ ilo @some/other/your-arguments
$ ilo @some/more/of/your-arguments
```

**Important**: In case your option contains a whitespace, you have to either put the entire option with its value in single/double quotes or use a whitespace between option and value like this:

```console
# quote the entire option
"--runtime-option=some option here"

# quote the value
--runtime-option "some option here"

# THIS WON'T WORK
--runtime-option="some option here"
```

You can use multiple arguments files which are evaluated in-order, e.g like this:

```console
$ ilo @first @second
```

You can mix argument files with regular CLI options as well:

```console
$ ilo shell @default-shell docker.io/library/eclipse-temurin:21
```

An argument file that opens a shell in a GraalVM image with a shared Maven cache looks like this, and is used by calling `ilo @dev/env`:

```
shell
--pull
--volume ${XDG_CACHE_HOME}/maven:/cache:z
--env MAVEN_ARGS=-Dmaven.repo.local=/cache
ghcr.io/graalvm/native-image-community:25
bash
```

## RC Files

In order to simplify/automate its usage, `ilo` will look for [run command](https://en.wikipedia.org/wiki/Run_commands) files in the following locations:

1. `.ilo/ilo.rc`
2. `.ilo.rc`

**Each** file found will be added in-order as an argument file to your invocation of `ilo` **before** any other options you specify in your terminal. You can change the locations to check by specifying the `ILO_RC` environment variable. Multiple locations can be given by separating them with a comma like this:

```console
$ export ILO_RC=some-file.rc,another-one.rc
$ ilo ...
```

In order to disable loading `.rc` files entirely, specify `--no-rc` in the command line before the actual `ilo` subcommand, like this:

```console
# do not load .rc files
$ ilo --no-rc shell ...
$ ilo --no-rc compose ...
$ ilo --no-rc devcontainer ...
$ ilo --no-rc devfile ...
$ ilo --no-rc @some-argument-file ...
```

### Trusting RC files

A `.rc` file can set any option, and option values are expanded by a host shell —
so command substitution like `$(...)` inside a `.rc` file runs on your machine
when `ilo` loads it. Because `.ilo/ilo.rc` and `.ilo.rc` are discovered
automatically from the current directory, `ilo` only loads such a file after you
have trusted it. The first time `ilo` finds an untrusted file it asks:

```console
$ ilo shell
ilo found an untrusted run command file: /path/to/project/.ilo.rc
Loading it lets it run arbitrary commands on your machine.
Trust and load this file from now on? [y/N]
```

Answering yes records the file in the trust store and loads it; from then on it
loads without asking. Trust is bound to the file's absolute path and a hash of
its content, so moving the file or changing its content asks again. When a file
you trusted before has changed, or a file it references has, the prompt says so,
so you know why you are being asked again:

```console
$ ilo shell
ilo: the run command file /path/to/project/.ilo.rc has changed since you trusted it.
Re-trusting it lets the new content run arbitrary commands on your machine.
Trust and load this file from now on? [y/N]
```

An `.rc` file can pull in other argument files with `@file`, and those can
reference further ones. Trust covers all of them, and the prompt lists them:

```console
$ ilo shell
ilo found an untrusted run command file: /path/to/project/.ilo.rc
Loading it lets it run arbitrary commands on your machine.
It also loads these argument files, and trusting covers them too:
  /path/to/project/dev/env
  /path/to/project/dev/local (missing)
Trust and load this file from now on? [y/N]
```

Changing any of these files asks again. A referenced file that is missing when you
trust the `.rc` file is remembered as missing, so creating it later asks again as
well. A relative reference is resolved against the current directory, not against
the directory of the file that contains it. Write each reference on a line of its
own: `ilo` also treats a whole line that starts with `@` as a file name, so
`@dev/env shell` lists both `dev/env` and `dev/env shell`. An `.rc` file that
references other files and was trusted by a version of `ilo` that did not track
them is asked about once more.

`ilo` refuses to load an `.rc` file without asking when its path or the path of a
referenced file contains a control character such as a line break or a tab, or when
it references a device or a pipe, whose content cannot be checked.

In a non-interactive session (for example CI) an untrusted file is **not** loaded.

The trust store lives at `$XDG_CONFIG_HOME/ilo/trusted-rc` (or
`~/.config/ilo/trusted-rc`); set the `ILO_TRUST_FILE` environment variable to use
a different location. Files you point to explicitly with `ILO_RC` are treated as
your own choice and are loaded without a trust prompt, together with the files they
reference.

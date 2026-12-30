# Contributing to Generic HA

Start with the [offline example](README.md#try-it-without-a-backend). For a bug report, include the MI version, JDK version, relevant operation, expected result and a minimal example using invented data. Replace any private hosts, identifiers, credentials and message bodies before posting.

## Where to make changes

| File | Responsibility |
| --- | --- |
| `src/ConnectorStep.java` | Template parameters, validation, per-message configuration and cached definitions |
| `src/GenericHaMediator.java` | Routing lifecycle, retry policy and JSON message handling |
| `src/EndpointSelector.java` | Resolving named endpoints and building the routing plan |
| `src/Contract.java` | Typed capture and rendering of JSON values |
| `build.mjs` | Operation forms, Synapse templates, sample flows and ZIP assembly |
| `tests/RunConnector.java` | Offline checks against the MI libraries |
| `tests/ReadPalette.java` | Optional VS Code connector parser checks |

Edit `examples/lookup.json` or the generator to change generated flows. The build regenerates `GenericHA-Forms.xml`, `GenericHA-SingleStep.xml`, `GenericHA-Fault.xml` and `offline/Demo-Local-Flow.xml`. Endpoint group membership belongs in the individual endpoint XML files.

## Before opening a pull request

1. Add a test for the changed behaviour, including an error case when applicable.
2. Run `node build.mjs` and `node test.mjs` with `MI_HOME` set. For UI changes, include `MI_LS_JAR` as described in the [build instructions](README.md#build-and-test).
3. Review the generated XML and run `git diff --check`. Keep build directories and binary packages outside source commits.
4. Explain any compatibility impact on existing forms or fault handling. Provide reproduction steps and specify which checks you ran.

This repository contains an independent connector. Publication through an external catalog is a separate review process.

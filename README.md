# Generic HA connector for WSO2 Micro Integrator

Route one JSON operation to providers with different request and response formats. The connector selects a named endpoint, builds the request for that provider, and maps the response back to a common contract. If a repeatable operation fails with a configured error, the connector rebuilds the next request from the original input.

This is an independent community project. It uses the endpoint definitions and transport facilities of WSO2 MI.

## Try it without a backend

The [offline example](examples/offline/) looks up an item. Provider A returns HTTP 503. Provider B expects a different JSON structure and returns a rating. Both calls run in local Synapse sequences.

```mermaid
flowchart LR
    Client["POST /lookup"] --> Route["Prefer A"]
    Route --> A["A · itemRef"]
    A -->|503| B["B · query.reference"]
    B -->|200| Result["Map rating to data.value"]
```

1. Build the [connector ZIP](#build-and-test) or use a built `mi-connector-genericha-1.0.0.zip`.
2. Open a sample MI project in VS Code. In the diagram, select **+ → Add Module → Import Module**, choose the connector ZIP without unpacking it, and select **Import**. Search for **Generic HA**.
3. Copy the following files into the project's `src/main/wso2mi/artifacts` directory. Keep endpoints, sequences and APIs in their respective subdirectories.

| Source in this repository | Destination |
| --- | --- |
| [All five endpoint XML files](examples/endpoints/) | `endpoints/` |
| [Demo-Local-A.xml](examples/offline/Demo-Local-A.xml), [Demo-Local-B.xml](examples/offline/Demo-Local-B.xml), [Demo-Local-Flow.xml](examples/offline/Demo-Local-Flow.xml) | `sequences/` |
| [Demo-Local-API.xml](examples/offline/Demo-Local-API.xml) | `apis/` |

4. Start the sample project. From the root of this repository, send the [sample request](examples/offline/request.json) to your local MI listener.

```sh
curl -i -H "Content-Type: application/json" --data-binary "@examples/offline/request.json" http://localhost:8290/examples/generic-ha/lookup
```

On Windows PowerShell, use `curl.exe`. Change the listener port if your runtime uses a different one.

**Input**

```json
{"itemId":"item-42","options":["rating","availability"]}
```

**Expected result** · HTTP 200

```json
{"data":{"value":4.5,"active":true,"provider":"B"}}
```

The endpoint hosts use the reserved `.invalid` domain. The offline example overrides the transport with `callSequence` for both providers. To inspect the two attempts, examine `genericHa.attempt` and `genericHa.provider` after Execute. The test suite also runs this sequence with the bundled request and expected response.

## Configure a flow

Choose either the [six visual operations](examples/GenericHA-Forms.xml) or a [single Execute operation](examples/GenericHA-SingleStep.xml) with a [JSON definition](examples/lookup.json). These two additional examples use native MI Call. Replace the placeholder addresses with your own test endpoints before using them.

| Operation | Purpose |
| --- | --- |
| Configure Providers | Register a provider ID, physical endpoint key, method, optional path and sequence hooks. Repeat for each provider. |
| Request Mapping | Capture fields from the common input and build the provider request. |
| Response Mapping | Convert a successful provider response to the common result. |
| Error Mapping | Map provider errors and optionally specify a technical fault contract. |
| Configure Routing | Select a physical endpoint, an ordered failover group or a round-robin group. Set replay limits and header forwarding here. |
| Execute | Run the selected flow and leave the mapped JSON and HTTP status in the message context. |

**Replay is opt-in.** The default is one attempt. Only enable retries for operations that are safe to repeat. A transport failure may occur after a provider has already processed the request.

See the [configuration reference](docs/configuration.md) for field types, fault handling, examples, and limitations.

## Build and test

The build uses Node.js built-ins and a local JDK. It reads the Synapse, Axis2 and Jackson libraries from your MI distribution. No npm installation is required.

| Component | Tested version |
| --- | --- |
| WSO2 Micro Integrator | 4.4.0 |
| WSO2 MI for VS Code | 4.2.5 |
| JDK | 17 |
| Node.js | 22 |

Set `MI_HOME` to the extracted MI directory containing `wso2/components/plugins`. Set `JAVA_HOME` to a JDK or put `java`, `javac` and `jar` on your path.

```sh
export MI_HOME=/opt/wso2mi-4.4.0
node build.mjs
node test.mjs
```

The build produces `dist/mi-connector-genericha-1.0.0.zip` and regenerates the visual and single-step XML from [lookup.json](examples/lookup.json). The ZIP contains the runtime classes, templates, form schemas, icons and license.

For the additional VS Code palette check, point `MI_LS_JAR` to `ls/mi-language-server-uber.jar` in the installed extension. For example, in PowerShell with the tested version installed under the default extension path, run the following after setting `MI_HOME`.

```powershell
$env:MI_LS_JAR = "$HOME\.vscode\extensions\wso2.micro-integrator-4.2.5\ls\mi-language-server-uber.jar"
node test.mjs
```

The tests use the actual Synapse library loader, endpoint selection, JSON mappings and asynchronous continuations. Test endpoints intercept outbound sends in memory. Running the tests requires no live provider and performs no deployment.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for the change and verification checklist. The project is distributed under the [Apache License 2.0](LICENSE).

# Routing and mapping reference

[Quick start](../README.md) · [Definition](../examples/lookup.json) · [Generated XML](../examples/GenericHA-Forms.xml)

## Choose a configuration style

**Visual operations.** Register each provider before its mappings. Each provider needs a distinct ID and a distinct physical endpoint key. Enter the shared ESB template once for each mapping type. Repeating it with different content raises a configuration error. Finish the sequence with Configure Routing and Execute.

**Single operation.** Put a complete definition in `definition` on Execute, optionally selecting a `routeAlias`. The [single-step example](../examples/GenericHA-SingleStep.xml) embeds the same provider contracts as the forms example. Omit the configuration operations when using this style.

Use trusted, deployment-controlled settings for definitions, route keys and hooks. A definition can invoke existing sequences. For user-selectable options, map a small set of public values to approved route aliases in the calling flow.

## Route selection

MI owns the endpoint addresses, timeout settings and suspension state. Map each provider to an existing named Address or HTTP endpoint. Accepted keys begin with a letter, contain up to 100 characters and use letters, digits, dots, underscores or hyphens.

| Alias in the example | MI key | Behaviour |
| --- | --- | --- |
| `firstOnly` | `Demo-Lookup-A` | Use A only |
| `secondOnly` | `Demo-Lookup-B` | Use B only |
| `preferA` | `Demo-Lookup-FO-A` | Try A first, then B when eligible |
| `preferB` | `Demo-Lookup-FO-B` | Try B first, then A when eligible |
| `balanced` | `Demo-Lookup-LB` | Rotate the initial provider using the MI round-robin algorithm |

In Configure Routing, `routeKey` is an MI endpoint key. In a definition, `routes` maps aliases to endpoint keys. A route object is also accepted, in which case only its `name` is used. The deployed endpoint XML determines membership and order. The sample's `mode` and `members` are descriptive.

Use named references in a dynamic failover or round-robin group. Each member must resolve to a distinct physical endpoint registered in the same definition. Inline members, nested groups and other balancing algorithms are unsupported. Selection skips unavailable candidates. A load-balancing group with failover disabled only considers its initial pick.

## JSON contracts

Prefix literal JSON in a form with `json:` so that a leading brace is treated as data. Application messages themselves use ordinary JSON. The templates are objects or arrays. A capture has the same variable name and type wherever it is reused.

| Step | Source of values | Output |
| --- | --- | --- |
| Request Mapping | `esb.input` | `providers[].input` |
| Response Mapping | `providers[].output` | `esb.output` |
| Error Mapping | `providers[].error` | `esb.error` |
| Technical fault | Connector metadata | `esb.fault` |

For instance, these are the two Request Mapping fields for B.

**ESB template**

```text
json:{"itemId":"$id:string","options":"$options:array"}
```

**Provider template**

```text
json:{"query":{"reference":"$id:string","include":"$options:array"},"version":2}
```

The input `{"itemId":"item-42","options":["rating"]}` becomes `{"query":{"reference":"item-42","include":["rating"]},"version":2}`.

- Values retain their JSON types. Valid types are `string`, `integer`, `number`, `boolean`, `object`, `array` and `json`.
- Add `?` to accept null or a missing leaf, for example `$note:string?`. The mapped value becomes null. Parent objects must exist.
- A capture occurs once on the source side. The output can refer to it more than once. Start a literal dollar-prefixed string with `$$`.
- Source object templates ignore extra fields. A literal in a source template must match. Array templates require the same length and order. Capture an entire list with `$items:array` for variable-length data.
- The response, error and fault outputs can use `$haProvider:string`, `$haStatus:integer`, `$haAttempt:integer` and `$haReason:string`. The technical fault template receives only these fields.

## Provider options

The connector is designed for JSON bodies. It accepts POST (default), PUT, PATCH and DELETE. Use a relative `path` starting with one slash for an optional REST URL suffix. Query strings and fragments are excluded. For multipart or binary protocols, use a dedicated adapter and keep the JSON contract at the connector boundary.

For an HTTP 2xx response, the connector normally uses Response Mapping. A provider can set `successWhen` to `{"pointer":"/success","equals":true}`. In the visual form, set `successPointer` to `/success` and `successEquals` to the JSON literal `true`. A value of false selects Error Mapping while retaining the upstream HTTP status. A missing discriminator is an invalid upstream response. Non-2xx responses use Error Mapping after any permitted retries.

| Hook | When it runs |
| --- | --- |
| `beforeCall` | After the attempt's request is mapped. Add provider-specific authentication here. |
| `callSequence` | Replaces the native Call. Return a JSON body and set Axis2 `HTTP_SC`. |
| `afterCall` | Before response mapping. The upstream body is available here. |
| `onFault` | On fault resumption, before the connector evaluates the fault. |
| `onComplete` | After the final response or technical fault has been mapped. Configured on the route. |

Each hook takes a named sequence key. Avoid re-entering the connector during an active invocation. Keep credentials and request-specific personal data out of definitions. A bounded cache holds up to 64 definitions, each limited to 131,072 serialized characters.

## Retries and transport errors

The connector sends each attempt to a single physical endpoint. Each new attempt uses the captured original input and a fresh header map. An unavailable endpoint skipped before a call does not consume an attempt.

- `maxAttempts` includes the initial call and defaults to 1. It cannot exceed 8 or the number of registered providers.
- More than one attempt requires `replaySafe=true` and an explicit set of codes. Use comma-separated values in the form. In a definition, use `"http":[502,503]` and `"transport":["101503"]` under `retry`.
- Only allow codes for which replay is safe in your operation. An ordinary business rejection should end the flow. When a retryable HTTP response has no eligible replacement, it is processed as the final response.
- `forwardHeaders` is an explicit allowlist. The connector excludes headers such as Authorization, Cookie, Host and Content-Type. Use each provider's hook to obtain its own credentials. The connector clears the transport headers on completion. Set any intended outgoing response headers in `onComplete` or afterward.

When transport failures should be handled by the connector, register [GenericHA-Fault](../examples/GenericHA-Fault.xml). Add this guarded branch to the caller's fault sequence, followed by its usual handling of unrelated faults.

```xml
<filter xmlns="http://ws.apache.org/ns/synapse"
        source="get-property('genericHa.phase')" regex="ready|calling|received">
  <then>
    <sequence key="GenericHA-Fault"/>
    <respond/>
  </then>
</filter>
```

Only a fault during `calling` can trigger a transport retry. Configure the surrounding MI fault handler for exceptions during setup and for any subsequent fault. Never invoke `resumeFault` for an unrelated error.

## Diagnostics

Inspect `genericHa.provider`, `genericHa.endpoint`, `genericHa.address`, `genericHa.attempt`, `genericHa.phase`, `genericHa.status` and `genericHa.reason`. The address is the endpoint's configured address or URI template. The selected key identifies the physical endpoint.

| Technical outcome | HTTP status |
| --- | --- |
| `INVALID_INPUT` | 400 |
| `UNKNOWN_ROUTE`, `ROUTE_CONFIGURATION`, `NO_READY_ENDPOINT` | 503 |
| `INVALID_HTTP_STATUS`, `INVALID_UPSTREAM_BODY`, `TRANSPORT_FAILURE`, `ADAPTER_FAILURE` | 502 |

Invalid definitions, such as a duplicate endpoint or an unbound template variable, raise a Synapse configuration exception. Handle those separately from provider responses.

# Gateway 7 silent lifecycle

Gateway conversations created from the Gateway list are saved locally before navigation. The selected profile and model are frozen in the conversation. The application-owned warmup uses the existing exact-model preparation journal and does not publish progress in the transcript. It retries transient failures with bounded backoff and stops when the saved selection changes or a definitive repair is required.

The existing durable prompt queue remains the owner of unsent input, attachments, ordering, authorization and delivery reconciliation. Chat displays actionable blocked states. Detailed model preparation remains available in Gateway settings and diagnostics.

For a durably admitted generation, the Gateway worker observes local model readiness before dispatch. A loadable model is prepared using a stable job-bound operation identity and the existing server preparation journal. Cancellation, shutdown, authority and the accepted deadline are checked during the wait. Remote providers retain their existing lifecycle. Backends without qualified router state retain their existing execution admission behavior.

Gateways advertising `queued_model_lifecycle_v1` can accept a saved conversation while an advertised local model is unloaded or loading. The readiness endpoint reports queue capacity separately from generation readiness. Android dispatches through the durable conversation contract only with fresh route evidence and negotiated capability support. Older Gateways retain the existing preparation path. A missing model, draining service, unavailable journal or full queue does not receive this permission.

## Qualification

The focused Python tests cover repeated observation, cancellation, revocation, shutdown, deadlines, remote providers and already-ready backends. Android tests cover background warmup ownership and retry. Physical Android-to-Windows testing, device timing, and full release qualification remain outstanding. The Android tests require the configured Gradle distribution and Android SDK.

# Assistant plugin runtime bridge

Host API 14 delegates task execution policy to the `meridian_assistant` plugin in `manh212/meridian-data`. The host supplies typed task models, Android services, microphone capture, network transport and accessibility operations. It contains small facades for the plugin runtime and keeps those ABI names stable under R8.

Policy implementations and their publication workflow live in Data. Host unit tests compile the pinned Data runtime only in the test source set; production host builds do not include it. Data CI also runs these task and voice confirmation tests against its own runtime sources before publication.

The assistant MPK requires host API 14. Install the transitional host update before installing that package. An older assistant remains usable for its original query features; new task policy requires the updated plugin. Default assistant selection remains an Android host responsibility.

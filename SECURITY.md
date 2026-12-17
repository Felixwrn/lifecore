# Security policy

The maintained version is LifeCore 2.2.x for Minecraft 26.4/Java 25. LifeCore 2.1.x,
2.0, 1.5 and earlier versions no longer receive security updates.
Report vulnerabilities through this repository's private GitHub security-advisory
flow. Do not include API keys, database passwords or player data in public issues.

Online challenges are declarative data, validated and digest-checked before they
are saved. Language files are data as well: only known text keys are read, and
values inserted into texts, such as player names, cannot add formatting.
Updates require a compatible stable release, matching manifest, SHA256 and plugin
identity; they are staged for restart, never hot-loaded. Operators control the
challenge index and release URLs and the explicit HTTPS host allowlist.

`audit.log` contains player names and UUIDs. Treat it like other player data.

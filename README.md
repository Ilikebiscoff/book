# Book Combiner

Fabric client mod for Minecraft 26.3 (Hypixel SkyBlock). Combines enchanted books 16 -> 1 at an anvil
(`/anvil` or a placed anvil), with smooth turns, a settings screen (`/bookmacro`), a HUD, a Bazaar
profit tracker (public Hypixel API, instant prices) and an auto-updater that pulls the `latest-build`
release of this repo.

Commands: `/bookmacro` (screen), `/bookmacro start [runs] | stop | pause | profit | update [check]`.
Keys: END stops, HOME pauses.

Build: `gradle build` (Gradle 9.4+, JDK 25). CI publishes `book-combiner-1.0.<run>.jar` to the
`latest-build` prerelease on every push.

Automating gameplay is against Hypixel's rules and can get an account banned. Use at your own risk.

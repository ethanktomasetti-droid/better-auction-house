# BetterAH (Fabric 26.2) — Modrinth Drag-and-Drop Project

Modrinth App only accepts compiled `.jar` files when dragging and dropping mods into an instance. Because a `.jar` must be compiled against Minecraft 26.2's obfuscated/official mappings using Fabric Loom, this zip gives you a **one-click project** with an automated GitHub Actions builder and local build scripts so you can generate `betterah-26.2-1.0.0.jar` in seconds.

## Option A: Build Online for Free (No Java/Gradle Setup Needed)
1. Create a free repository on **GitHub** and upload all files from this zip.
2. Open the **Actions** tab in your GitHub repository and run **Build BetterAH Jar** (or it runs automatically on push).
3. Download the `betterah-26.2-mod-jar` artifact, extract `betterah-26.2-1.0.0.jar`, and **drag and drop it straight into the Modrinth App** (alongside **Fabric API 0.161.1+26.2**).

## Option B: Build Locally in One Click
1. Install **JDK 25** and **Gradle 9.5.1** (or open this folder in **IntelliJ IDEA** / **VS Code**).
2. Double-click `build-mod.bat` (Windows) or run `./build-mod.sh` (Mac/Linux).
3. Open `build/libs/` and **drag `betterah-26.2-1.0.0.jar` directly into your Modrinth instance**.

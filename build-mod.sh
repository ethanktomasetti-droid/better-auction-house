#!/usr/bin/env bash
set -e
echo "Building BetterAH 26.2 Mod Jar..."
gradle build
echo "Done! Drag build/libs/betterah-26.2-1.0.0.jar directly into your Modrinth instance!"

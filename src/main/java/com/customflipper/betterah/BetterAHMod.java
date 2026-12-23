package com.customflipper.betterah;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BetterAHMod implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(
                ClientCommandManager.literal("bah")
                    .executes(context -> {
                        openDashboard(context.getSource().getClient(), null);
                        return 1;
                    })
                    .then(ClientCommandManager.argument("budget", StringArgumentType.word())
                        .executes(context -> {
                            String budgetArg = StringArgumentType.getString(context, "budget");
                            openDashboard(context.getSource().getClient(), budgetArg);
                            return 1;
                        })
                    )
            );
        });
    }

    private void openDashboard(Minecraft client, String budgetArg) {
        if (budgetArg != null) {
            MarketScanner.setBudgetFromString(budgetArg);
        }
        client.execute(() -> {
            client.gui.setScreen(new BetterAHScreen(client.gui.screen()));
            if (!MarketScanner.hasData() && !MarketScanner.isFetching()) {
                MarketScanner.refreshAsync();
            }
        });
    }

    public record BinFlip(
            String uuid,
            String name,
            long buyPrice,
            long sellPrice,
            long tax,
            long profit,
            double roi,
            String tags
    ) {}

    public record PetFlip(
            String uuid,
            String displayName,
            long lvl1Buy,
            long lvl100Sell,
            long tax,
            long profit,
            double coinsPerXp
    ) {}

    public record CraftFlip(
            String name,
            long craftCost,
            long sellPrice,
            long tax,
            long profit,
            double roi
    ) {}

    public static class MarketScanner {

        private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .build();

        private static final Pattern PET_LEVEL_PATTERN = Pattern.compile("^\\[Lvl (\\d+)\\]\\s*(.+)$", Pattern.CASE_INSENSITIVE);

        private static final Map<String, Long> PET_XP_100 = Map.of(
                "COMMON", 5_624_785L,
                "UNCOMMON", 8_644_220L,
                "RARE", 12_626_665L,
                "EPIC", 18_608_500L,
                "LEGENDARY", 25_353_230L,
                "MYTHIC", 25_353_230L
        );

        private record MaterialReq(String id, int qty) {}
        private record CraftRecipe(String name, List<MaterialReq> materials) {}

        private static final List<CraftRecipe> CRAFT_RECIPES = List.of(
                new CraftRecipe("Super Compactor 3000", List.of(
                        new MaterialReq("ENCHANTED_COBBLESTONE", 448),
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 1)
                )),
                new CraftRecipe("Personal Compactor 4000", List.of(
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 7),
                        new MaterialReq("SUPER_COMPACTOR_3000", 1)
                )),
                new CraftRecipe("Personal Compactor 5000", List.of(
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 14),
                        new MaterialReq("PERSONAL_COMPACTOR_4000", 1)
                )),
                new CraftRecipe("Enchanted Lava Bucket", List.of(
                        new MaterialReq("ENCHANTED_COAL_BLOCK", 2),
                        new MaterialReq("IRON_INGOT", 3)
                )),
                new CraftRecipe("Juju Shortbow", List.of(
                        new MaterialReq("ENCHANTED_EYE_OF_ENDER", 32),
                        new MaterialReq("ENCHANTED_STRING", 192),
                        new MaterialReq("NULL_OVOID", 32),
                        new MaterialReq("ENCHANTED_QUARTZ_BLOCK", 32)
                ))
        );

        private static volatile boolean fetching = false;
        private static volatile boolean derpyMode = false;
        private static volatile long maxBudget = 0L;
        private static volatile String lastUpdated = "Never";
        private static volatile String statusMessage = "Click Refresh or run /bah to load live AH data.";

        private static volatile List<BinFlip> binFlips = List.of();
        private static volatile List<PetFlip> petFlips = List.of();
        private static volatile List<CraftFlip> craftFlips = List.of();

        public static boolean isFetching() { return fetching; }
        public static boolean isDerpyMode() { return derpyMode; }
        public static long getMaxBudget() { return maxBudget; }
        public static String getLastUpdated() { return lastUpdated; }
        public static String getStatusMessage() { return statusMessage; }
        public static boolean hasData() { return !binFlips.isEmpty() || !petFlips.isEmpty() || !craftFlips.isEmpty(); }

        public static List<BinFlip> getBinFlips() { return binFlips; }
        public static List<PetFlip> getPetFlips() { return petFlips; }
        public static List<CraftFlip> getCraftFlips() { return craftFlips; }

        public static void toggleDerpyMode() {
            derpyMode = !derpyMode;
            refreshAsync();
        }

        public static void setBudgetFromString(String raw) {
            if (raw == null || raw.isBlank()) return;
            String clean = raw.trim().toLowerCase(Locale.ROOT);
            try {
                if (clean.equals("reset") || clean.equals("all") || clean.equals("0")) {
                    maxBudget = 0L;
                } else if (clean.endsWith("b")) {
                    maxBudget = (long) (Double.parseDouble(clean.substring(0, clean.length() - 1)) * 1_000_000_000L);
                } else if (clean.endsWith("m")) {
                    maxBudget = (long) (Double.parseDouble(clean.substring(0, clean.length() - 1)) * 1_000_000L);
                } else if (clean.endsWith("k")) {
                    maxBudget = (long) (Double.parseDouble(clean.substring(0, clean.length() - 1)) * 1_000L);
                } else {
                    maxBudget = Long.parseLong(clean);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        public static long calculateTotalAHTax(long sellPrice, boolean isDerpy) {
            double listingRate = 0.01;
            if (sellPrice > 100_000_000L) {
                listingRate = 0.025;
            } else if (sellPrice > 10_000_000L) {
                listingRate = 0.02;
            }

            long listingFee = Math.round(sellPrice * listingRate);
            long durationFee = 1_200L;

            long claimTax = 0L;
            if (sellPrice > 1_000_000L) {
                double claimRate = isDerpy ? 0.04 : 0.01;
                long rawClaim = Math.round(sellPrice * claimRate);
                claimTax = isDerpy ? rawClaim : Math.min(rawClaim, sellPrice - 1_000_000L);
            }

            return listingFee + claimTax + durationFee;
        }

        public static String formatCoins(long amount) {
            long abs = Math.abs(amount);
            String sign = amount < 0 ? "-" : "";
            if (abs >= 1_000_000_000L) return String.format(Locale.US, "%s%.2fB", sign, abs / 1_000_000_000.0);
            if (abs >= 1_000_000L) return String.format(Locale.US, "%s%.2fM", sign, abs / 1_000_000.0);
            if (abs >= 1_000L) return String.format(Locale.US, "%s%.1fK", sign, abs / 1_000.0);
            return sign + abs;
        }

        public static void refreshAsync() {
            if (fetching) return;
            fetching = true;
            statusMessage = "Fetching Hypixel v2 Auctions & Bazaar...";

            CompletableFuture.runAsync(() -> {
                try {
                    JsonObject bzRoot = fetchJson("https://api.hypixel.net/v2/skyblock/bazaar");
                    JsonObject bzProducts = bzRoot.has("products") ? bzRoot.getAsJsonObject("products") : new JsonObject();

                    JsonObject page0 = fetchJson("https://api.hypixel.net/v2/skyblock/auctions?page=0");
                    int totalPages = Math.min(page0.has("totalPages") ? page0.get("totalPages").getAsInt() : 1, 25);

                    List<JsonObject> allAuctions = new ArrayList<>();
                    appendPageAuctions(page0, allAuctions);

                    for (int p = 1; p < totalPages; p++) {
                        statusMessage = "Scanning AH page " + (p + 1) + "/" + totalPages + "...";
                        JsonObject pageData = fetchJson("https://api.hypixel.net/v2/skyblock/auctions?page=" + p);
                        appendPageAuctions(pageData, allAuctions);
                    }

                    processMarketData(allAuctions, bzProducts);

                    lastUpdated = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
                    statusMessage = "Loaded " + allAuctions.size() + " BIN/active auctions (" + totalPages + " pages).";
                } catch (Exception e) {
                    statusMessage = "API Error: " + e.getMessage();
                } finally {
                    fetching = false;
                }
            });
        }

        private static JsonObject fetchJson(String url) throws Exception {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "BetterAH-Fabric-26.2/1.0")
                    .GET()
                    .build();
            HttpResponse<String> res = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
            return JsonParser.parseString(res.body()).getAsJsonObject();
        }

        private static void appendPageAuctions(JsonObject pageObj, List<JsonObject> target) {
            if (pageObj != null && pageObj.has("auctions")) {
                JsonArray arr = pageObj.getAsJsonArray("auctions");
                for (JsonElement el : arr) {
                    if (el.isJsonObject()) {
                        target.add(el.getAsJsonObject());
                    }
                }
            }
        }

        private record RawBin(String uuid, String name, String tier, long price, String tags) {}
        private record RawPet(String uuid, String name, String petName, int level, String tier, long price) {}

        private static void processMarketData(List<JsonObject> auctions, JsonObject bzProducts) {
            Map<String, List<RawBin>> binGroups = new HashMap<>();
            Map<String, List<RawPet>> petGroups = new HashMap<>();
            List<RawBin> allBinsFlat = new ArrayList<>();

            for (JsonObject auc : auctions) {
                boolean isBin = auc.has("bin") && auc.get("bin").getAsBoolean();
                boolean claimed = auc.has("claimed") && auc.get("claimed").getAsBoolean();
                if (!isBin || claimed) continue;

                long price = auc.has("starting_bid") ? auc.get("starting_bid").getAsLong() : 0L;
                if (price <= 0 || (maxBudget > 0 && price > maxBudget)) continue;

                String uuid = auc.has("uuid") ? auc.get("uuid").getAsString() : "";
                String name = auc.has("item_name") ? auc.get("item_name").getAsString() : "";
                String tier = auc.has("tier") ? auc.get("tier").getAsString() : "COMMON";
                String lore = auc.has("item_lore") ? auc.get("item_lore").getAsString() : "";

                Matcher petMatcher = PET_LEVEL_PATTERN.matcher(name);
                if (petMatcher.matches()) {
                    int lvl = Integer.parseInt(petMatcher.group(1));
                    String petName = petMatcher.group(2).trim();
                    String key = petName + "|" + tier;
                    petGroups.computeIfAbsent(key, k -> new ArrayList<>())
                            .add(new RawPet(uuid, name, petName, lvl, tier, price));
                } else {
                    String tags = extractModifierTags(name, lore);
                    RawBin item = new RawBin(uuid, name, tier, price, tags);
                    allBinsFlat.add(item);
                    String key = normalizeItemName(name) + "|" + tier;
                    binGroups.computeIfAbsent(key, k -> new ArrayList<>()).add(item);
                }
            }

            List<BinFlip> foundBins = new ArrayList<>();
            for (List<RawBin> group : binGroups.values()) {
                if (group.size() < 3) continue;
                group.sort(Comparator.comparingLong(RawBin::price));

                RawBin lowest = group.get(0);
                RawBin second = group.get(1);
                RawBin third = group.get(2);

                long targetSell = Math.round(second.price() * 0.99);
                long tax = calculateTotalAHTax(targetSell, derpyMode);
                long netProfit = targetSell - lowest.price() - tax;
                double roi = (netProfit * 100.0) / lowest.price();

                if (netProfit >= 150_000L && roi >= 4.0 && second.price() <= third.price() * 1.25) {
                    foundBins.add(new BinFlip(
                            lowest.uuid(), lowest.name(), lowest.price(), targetSell, tax, netProfit, roi, lowest.tags()
                    ));
                }
            }
            foundBins.sort((a, b) -> Long.compare(b.profit(), a.profit()));
            binFlips = foundBins.size() > 50 ? foundBins.subList(0, 50) : foundBins;

            List<PetFlip> foundPets = new ArrayList<>();
            for (List<RawPet> group : petGroups.values()) {
                RawPet lvl1 = group.stream()
                        .filter(p -> p.level() <= 10)
                        .min(Comparator.comparingLong(RawPet::price))
                        .orElse(null);
                RawPet lvl100 = group.stream()
                        .filter(p -> p.level() == 100)
                        .min(Comparator.comparingLong(RawPet::price))
                        .orElse(null);

                if (lvl1 == null || lvl100 == null) continue;

                long targetSell = Math.round(lvl100.price() * 0.99);
                long tax = calculateTotalAHTax(targetSell, derpyMode);
                long netSpread = targetSell - lvl1.price() - tax;
                long xpNeeded = PET_XP_100.getOrDefault(lvl1.tier().toUpperCase(Locale.ROOT), 25_353_230L);
                double coinsPerXp = (double) netSpread / xpNeeded;

                if (netSpread >= 1_000_000L) {
                    foundPets.add(new PetFlip(
                            lvl1.uuid(),
                            "[" + lvl1.tier() + "] " + lvl1.petName(),
                            lvl1.price(),
                            targetSell,
                            tax,
                            netSpread,
                            coinsPerXp
                    ));
                }
            }
            foundPets.sort((a, b) -> Double.compare(b.coinsPerXp(), a.coinsPerXp()));
            petFlips = foundPets.size() > 50 ? foundPets.subList(0, 50) : foundPets;

            List<CraftFlip> foundCrafts = new ArrayList<>();
            for (CraftRecipe recipe : CRAFT_RECIPES) {
                double totalMatCost = 0.0;
                boolean missing = false;

                for (MaterialReq mat : recipe.materials()) {
                    if (!bzProducts.has(mat.id())) {
                        missing = true;
                        break;
                    }
                    JsonObject prod = bzProducts.getAsJsonObject(mat.id());
                    if (!prod.has("quick_status")) {
                        missing = true;
                        break;
                    }
                    JsonObject qs = prod.getAsJsonObject("quick_status");
                    double orderPrice = qs.has("sellPrice") ? qs.get("sellPrice").getAsDouble() : 0.0;
                    if (orderPrice <= 0) {
                        missing = true;
                        break;
                    }
                    totalMatCost += orderPrice * mat.qty();
                }

                if (missing || totalMatCost <= 0) continue;

                long lowestAh = allBinsFlat.stream()
                        .filter(b -> b.name().contains(recipe.name()))
                        .mapToLong(RawBin::price)
                        .min()
                        .orElse(0L);

                if (lowestAh <= 0) continue;

                long craftCost = Math.round(totalMatCost);
                long targetSell = Math.round(lowestAh * 0.99);
                long tax = calculateTotalAHTax(targetSell, derpyMode);
                long netProfit = targetSell - craftCost - tax;
                double roi = (netProfit * 100.0) / craftCost;

                if (netProfit > 0) {
                    foundCrafts.add(new CraftFlip(
                            recipe.name(), craftCost, targetSell, tax, netProfit, roi
                    ));
                }
            }
            foundCrafts.sort((a, b) -> Long.compare(b.profit(), a.profit()));
            craftFlips = foundCrafts;
        }

        private static String normalizeItemName(String name) {
            return name.replace("✪", "")
                    .replace("➊", "")
                    .replace("➋", "")
                    .replace("➌", "")
                    .replace("➍", "")
                    .replace("➎", "")
                    .replace("✦", "")
                    .trim();
        }

        private static String extractModifierTags(String name, String lore) {
            String lowerLore = lore.toLowerCase(Locale.ROOT);
            List<String> tags = new ArrayList<>();
            if (lowerLore.contains("recombobulated") || lowerLore.contains("§k")) tags.add("Recomb");
            if (lowerLore.contains("fuming")) tags.add("Fuming");
            if (lowerLore.contains("legion v") || lowerLore.contains("soul eater v") || lowerLore.contains("wisdom v")) tags.add("Ult V");
            if (lowerLore.contains("jasper") || lowerLore.contains("topaz") || lowerLore.contains("jade")) tags.add("Gems");
            if (name.contains("✪✪✪✪✪")) tags.add("5★");
            return tags.isEmpty() ? "Clean" : String.join(", ", tags);
        }
    }

    public static class BetterAHScreen extends Screen {

        private enum Tab {
            BIN_FLIPS,
            PET_XP,
            BZ_AH
        }

        private final Screen parent;
        private Tab currentTab = Tab.BIN_FLIPS;
        private int scrollOffset = 0;

        public BetterAHScreen(Screen parent) {
            super(Component.literal("BetterAH - SkyBlock Flipper"));
            this.parent = parent;
        }

        @Override
        protected void init() {
            int panelW = Math.min(this.width - 30, 620);
            int panelH = Math.min(this.height - 30, 340);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;

            this.addRenderableWidget(Button.builder(
                    Component.literal(MarketScanner.isDerpyMode() ? "§cDerpy: ON" : "§7Derpy: OFF"),
                    btn -> {
                        MarketScanner.toggleDerpyMode();
                        btn.setMessage(Component.literal(MarketScanner.isDerpyMode() ? "§cDerpy: ON" : "§7Derpy: OFF"));
                    }
            ).bounds(x + panelW - 155, y + 6, 74, 18).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("§aRefresh"),
                    btn -> MarketScanner.refreshAsync()
            ).bounds(x + panelW - 76, y + 6, 66, 18).build());

            int tabY = y + 36;
            this.addRenderableWidget(Button.builder(
                    Component.literal("Best BIN Flips"),
                    btn -> { this.currentTab = Tab.BIN_FLIPS; this.scrollOffset = 0; }
            ).bounds(x + 12, tabY, 110, 20).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("Pet XP Levelling"),
                    btn -> { this.currentTab = Tab.PET_XP; this.scrollOffset = 0; }
            ).bounds(x + 126, tabY, 115, 20).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("BZ -> AH Craft Flips"),
                    btn -> { this.currentTab = Tab.BZ_AH; this.scrollOffset = 0; }
            ).bounds(x + 245, tabY, 125, 20).build());
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            this.renderBackground(graphics, mouseX, mouseY, delta);

            int panelW = Math.min(this.width - 30, 620);
            int panelH = Math.min(this.height - 30, 340);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;

            graphics.fill(x, y, x + panelW, y + panelH, 0xEA12141A);
            graphics.fill(x, y, x + panelW, y + 2, 0xFFFFAA00);

            String budgetText = MarketScanner.getMaxBudget() > 0
                    ? " §8| §bCap: " + MarketScanner.formatCoins(MarketScanner.getMaxBudget())
                    : "";
            graphics.drawString(this.font, "§6§lBetterAH §7- SkyBlock Flip & Pet XP Dashboard" + budgetText, x + 12, y + 8, 0xFFFFFF);
            graphics.drawString(this.font, "§7Updated: §f" + MarketScanner.getLastUpdated() + " §8| §7" + MarketScanner.getStatusMessage(), x + 12, y + 20, 0xAAAAAA);

            int listY = y + 62;
            graphics.fill(x + 12, listY, x + panelW - 12, listY + 16, 0xFF20242E);

            int rowStartY = listY + 18;
            int rowHeight = 16;
            int maxVisible = Math.max(1, (panelH - 92) / rowHeight);

            if (this.currentTab == Tab.BIN_FLIPS) {
                graphics.drawString(this.font, "§eItem (Click to /viewauction)", x + 16, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eBuy", x + 235, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eSell", x + 295, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eTax", x + 355, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§aNet Profit (ROI)", x + 415, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§bMods", x + 535, listY + 4, 0xFFFFFF);

                List<BinFlip> list = MarketScanner.getBinFlips();
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);
                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    BinFlip item = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? 0xC8191C24 : 0xC81E222B);
                    graphics.drawString(this.font, trim(item.name(), 34), x + 16, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(item.buyPrice()), x + 235, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(item.sellPrice()), x + 295, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§c-" + MarketScanner.formatCoins(item.tax()), x + 355, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, String.format("§a+%s §7(%.1f%%)", MarketScanner.formatCoins(item.profit()), item.roi()), x + 415, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§b" + item.tags(), x + 535, ry + 4, 0xFFFFFF);
                }
            } else if (this.currentTab == Tab.PET_XP) {
                graphics.drawString(this.font, "§ePet (Click Lvl 1 to Inspect)", x + 16, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eLvl 1", x + 235, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eLvl 100", x + 295, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eTax", x + 360, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§aNet Margin", x + 420, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§dCoins/XP", x + 515, listY + 4, 0xFFFFFF);

                List<PetFlip> list = MarketScanner.getPetFlips();
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);
                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    PetFlip pet = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? 0xC8191C24 : 0xC81E222B);
                    graphics.drawString(this.font, trim(pet.displayName(), 34), x + 16, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(pet.lvl1Buy()), x + 235, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(pet.lvl100Sell()), x + 295, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§c-" + MarketScanner.formatCoins(pet.tax()), x + 360, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§a+" + MarketScanner.formatCoins(pet.profit()), x + 420, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, String.format("§d%.2f c/xp", pet.coinsPerXp()), x + 515, ry + 4, 0xFFFFFF);
                }
            } else if (this.currentTab == Tab.BZ_AH) {
                graphics.drawString(this.font, "§eCraftable Item", x + 16, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eBZ Order Cost", x + 235, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eAH LBIN", x + 325, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§eTax", x + 395, listY + 4, 0xFFFFFF);
                graphics.drawString(this.font, "§aNet Profit (ROI)", x + 465, listY + 4, 0xFFFFFF);

                List<CraftFlip> list = MarketScanner.getCraftFlips();
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);
                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    CraftFlip craft = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? 0xC8191C24 : 0xC81E222B);
                    graphics.drawString(this.font, trim(craft.name(), 34), x + 16, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(craft.craftCost()), x + 235, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§f" + MarketScanner.formatCoins(craft.sellPrice()), x + 325, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, "§c-" + MarketScanner.formatCoins(craft.tax()), x + 395, ry + 4, 0xFFFFFF);
                    graphics.drawString(this.font, String.format("§a+%s §7(%.1f%%)", MarketScanner.formatCoins(craft.profit()), craft.roi()), x + 465, ry + 4, 0xFFFFFF);
                }
            }

            super.render(graphics, mouseX, mouseY, delta);
        }

        private void renderEmptyHintIfNeeded(GuiGraphics graphics, boolean isEmpty, int x, int y) {
            if (isEmpty) {
                String msg = MarketScanner.isFetching()
                        ? "§eScanning Hypixel API pages, please wait..."
                        : "§7No matching flips found. Click §aRefresh §7or run §f/bah reset§7.";
                graphics.drawString(this.font, msg, x, y, 0xCCCCCC);
            }
        }

        private String trim(String text, int maxLen) {
            return text.length() <= maxLen ? text : text.substring(0, maxLen - 2) + "..";
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (super.mouseClicked(mouseX, mouseY, button)) {
                return true;
            }

            int panelW = Math.min(this.width - 30, 620);
            int panelH = Math.min(this.height - 30, 340);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;
            int rowStartY = y + 80;
            int rowHeight = 16;

            if (mouseX >= x + 12 && mouseX <= x + panelW - 12 && mouseY >= rowStartY && mouseY <= y + panelH - 10) {
                int clickedIdx = (int) ((mouseY - rowStartY) / rowHeight) + scrollOffset;
                String targetUuid = null;

                if (this.currentTab == Tab.BIN_FLIPS && clickedIdx < MarketScanner.getBinFlips().size()) {
                    targetUuid = MarketScanner.getBinFlips().get(clickedIdx).uuid();
                } else if (this.currentTab == Tab.PET_XP && clickedIdx < MarketScanner.getPetFlips().size()) {
                    targetUuid = MarketScanner.getPetFlips().get(clickedIdx).uuid();
                }

                if (targetUuid != null && !targetUuid.isEmpty() && this.minecraft != null && this.minecraft.player != null) {
                    this.minecraft.gui.setScreen(null);
                    this.minecraft.player.connection.sendCommand("viewauction " + targetUuid);
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            int size = switch (this.currentTab) {
                case BIN_FLIPS -> MarketScanner.getBinFlips().size();
                case PET_XP -> MarketScanner.getPetFlips().size();
                case BZ_AH -> MarketScanner.getCraftFlips().size();
            };

            if (verticalAmount < 0 && scrollOffset + 10 < size) {
                scrollOffset++;
                return true;
            } else if (verticalAmount > 0 && scrollOffset > 0) {
                scrollOffset--;
                return true;
            }
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }

        @Override
        public void onClose() {
            if (this.minecraft != null) {
                this.minecraft.gui.setScreen(this.parent);
            }
        }
    }
}

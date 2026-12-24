package com.customflipper.betterah;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BetterAH - Single-File Fabric 26.2 Client Mod (Mossy Forest Edition)
 *
 * Required fabric.mod.json entrypoint:
 *   "client": [ "com.customflipper.betterah.BetterAHMod" ]
 */
public class BetterAHMod implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(
                ClientCommands.literal("bah")
                    .executes(context -> {
                        openDashboard(context.getSource().getClient(), null);
                        return 1;
                    })
                    .then(ClientCommands.argument("budget", StringArgumentType.word())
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
            client.gui.setScreen(new BetterAHScreen(null));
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
            String tags,
            int activeSupply,
            long demandScore
    ) {}

    public record PetFlip(
            String uuid,
            String displayName,
            long lvl1Buy,
            long lvl100Sell,
            long tax,
            long profit,
            double coinsPerXp,
            int activeSupply
    ) {}

    public record CraftFlip(
            String name,
            long craftCost,
            long sellPrice,
            long tax,
            long profit,
            double roi,
            int activeSupply,
            long weeklyDemand
    ) {}

    public static class MarketScanner {

        private static final String HYPIXEL_HOST = "api.hypixel.net";
        private static final String BAZAAR_PATH = "/v2/skyblock/bazaar";
        private static final String AUCTIONS_PATH = "/v2/skyblock/auctions";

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
        private record CraftRecipe(String name, String bzEquivalentId, List<MaterialReq> materials) {}

        private static final List<CraftRecipe> CRAFT_RECIPES = List.of(
                new CraftRecipe("Super Compactor 3000", "SUPER_COMPACTOR_3000", List.of(
                        new MaterialReq("ENCHANTED_COBBLESTONE", 448),
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 1)
                )),
                new CraftRecipe("Personal Compactor 4000", "PERSONAL_COMPACTOR_4000", List.of(
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 7),
                        new MaterialReq("SUPER_COMPACTOR_3000", 1)
                )),
                new CraftRecipe("Personal Compactor 5000", "PERSONAL_COMPACTOR_5000", List.of(
                        new MaterialReq("ENCHANTED_REDSTONE_BLOCK", 14),
                        new MaterialReq("PERSONAL_COMPACTOR_4000", 1)
                )),
                new CraftRecipe("Enchanted Lava Bucket", "ENCHANTED_LAVA_BUCKET", List.of(
                        new MaterialReq("ENCHANTED_COAL_BLOCK", 2),
                        new MaterialReq("IRON_INGOT", 3)
                )),
                new CraftRecipe("Juju Shortbow", "", List.of(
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

        public static String formatCompactCount(long count) {
            if (count >= 1_000_000L) return String.format(Locale.US, "%.1fM", count / 1_000_000.0);
            if (count >= 1_000L) return String.format(Locale.US, "%.1fK", count / 1_000.0);
            return String.valueOf(count);
        }

        public static void refreshAsync() {
            if (fetching) return;
            fetching = true;
            statusMessage = "Fetching Hypixel v2 Auctions & Bazaar...";

            CompletableFuture.runAsync(() -> {
                try {
                    URI bazaarUri = new URI("https", HYPIXEL_HOST, BAZAAR_PATH, null);
                    CompletableFuture<JsonObject> bzFuture = CompletableFuture.supplyAsync(() -> fetchJsonUnchecked(bazaarUri));

                    URI page0Uri = new URI("https", HYPIXEL_HOST, AUCTIONS_PATH, "page=0", null);
                    JsonObject page0 = fetchJson(page0Uri);

                    int rawPages = page0.has("totalPages") ? page0.get("totalPages").getAsInt() : 1;
                    int totalPages = Math.min(rawPages, 15);

                    List<JsonObject> allAuctions = Collections.synchronizedList(new ArrayList<>());
                    appendPageAuctions(page0, allAuctions);

                    if (totalPages > 1) {
                        statusMessage = "Scanning " + totalPages + " AH pages...";
                        List<CompletableFuture<Void>> pageTasks = new ArrayList<>();
                        for (int p = 1; p < totalPages; p++) {
                            final int pageNum = p;
                            pageTasks.add(CompletableFuture.runAsync(() -> {
                                try {
                                    URI pageUri = new URI("https", HYPIXEL_HOST, AUCTIONS_PATH, "page=" + pageNum, null);
                                    JsonObject pageData = fetchJson(pageUri);
                                    appendPageAuctions(pageData, allAuctions);
                                } catch (Exception ignored) {
                                }
                            }));
                        }
                        CompletableFuture.allOf(pageTasks.toArray(new CompletableFuture[0]))
                                .get(12, TimeUnit.SECONDS);
                    }

                    JsonObject bzRoot = bzFuture.get(8, TimeUnit.SECONDS);
                    JsonObject bzProducts = bzRoot.has("products") ? bzRoot.getAsJsonObject("products") : new JsonObject();

                    processMarketData(allAuctions, bzProducts);

                    lastUpdated = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
                    statusMessage = "Loaded " + allAuctions.size() + " auctions (" + totalPages + " pages).";
                } catch (Exception e) {
                    statusMessage = "Load failed (" + e.getClass().getSimpleName() + ") - click Refresh.";
                } finally {
                    fetching = false;
                }
            });
        }

        private static JsonObject fetchJsonUnchecked(URI uri) {
            try {
                return fetchJson(uri);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private static JsonObject fetchJson(URI uri) throws Exception {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "BetterAH-Fabric-26.2/1.0")
                    .GET()
                    .build();
            HttpResponse<String> res = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new RuntimeException("HTTP " + res.statusCode());
            }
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

        private record RawBin(String uuid, String name, String cleanName, String tier, long price, String tags) {}
        private record RawPet(String uuid, String name, String petName, int level, String tier, long price) {}

        private static void processMarketData(List<JsonObject> auctions, JsonObject bzProducts) {
            Map<String, Long> bzWeeklyVolumeById = new HashMap<>();
            for (Map.Entry<String, JsonElement> entry : bzProducts.entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    JsonObject prod = entry.getValue().getAsJsonObject();
                    if (prod.has("quick_status")) {
                        JsonObject qs = prod.getAsJsonObject("quick_status");
                        long sellWeek = qs.has("sellMovingWeek") ? qs.get("sellMovingWeek").getAsLong() : 0L;
                        long buyWeek = qs.has("buyMovingWeek") ? qs.get("buyMovingWeek").getAsLong() : 0L;
                        bzWeeklyVolumeById.put(entry.getKey(), Math.max(sellWeek, buyWeek));
                    }
                }
            }

            Map<String, List<RawBin>> binGroups = new HashMap<>();
            Map<String, List<RawPet>> petGroups = new HashMap<>();
            List<RawBin> allBinsFlat = new ArrayList<>();

            for (JsonObject auc : auctions) {
                boolean isBin = auc.has("bin") && auc.get("bin").getAsBoolean();
                boolean claimed = auc.has("claimed") && auc.get("claimed").getAsBoolean();
                if (!isBin || claimed) continue;

                long price = auc.has("starting_bid") ? auc.get("starting_bid").getAsLong() : 0L;
                if (price <= 0) continue;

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
                    String cleanName = normalizeItemName(name);
                    RawBin item = new RawBin(uuid, name, cleanName, tier, price, tags);
                    allBinsFlat.add(item);
                    String key = cleanName + "|" + tier + "|" + tags;
                    binGroups.computeIfAbsent(key, k -> new ArrayList<>()).add(item);
                }
            }

            List<BinFlip> foundBins = new ArrayList<>();
            for (List<RawBin> group : binGroups.values()) {
                int supply = group.size();
                if (supply < 3) continue;
                group.sort(Comparator.comparingLong(RawBin::price));

                RawBin lowest = group.get(0);
                if (maxBudget > 0 && lowest.price() > maxBudget) continue;

                RawBin second = group.get(1);
                RawBin third = group.get(2);

                long targetSell = Math.round(second.price() * 0.99);
                long tax = calculateTotalAHTax(targetSell, derpyMode);
                long netProfit = targetSell - lowest.price() - tax;
                double roi = (netProfit * 100.0) / lowest.price();

                String guessedBzId = lowest.cleanName().toUpperCase(Locale.ROOT)
                        .replaceAll("[^A-Z0-9 ]", "")
                        .trim()
                        .replace(' ', '_');
                long bzWeekVol = bzWeeklyVolumeById.getOrDefault(guessedBzId, 0L);

                long demandScore = (supply * 100L) + (bzWeekVol / 10L);

                if (netProfit >= 150_000L && roi >= 4.0 && second.price() <= third.price() * 1.25) {
                    foundBins.add(new BinFlip(
                            lowest.uuid(),
                            lowest.name(),
                            lowest.price(),
                            targetSell,
                            tax,
                            netProfit,
                            roi,
                            lowest.tags(),
                            supply,
                            demandScore
                    ));
                }
            }
            foundBins.sort((a, b) -> Long.compare(b.profit(), a.profit()));
            binFlips = foundBins;

            List<PetFlip> foundPets = new ArrayList<>();
            for (List<RawPet> group : petGroups.values()) {
                int supply = group.size();
                RawPet lvl1 = group.stream()
                        .filter(p -> p.level() <= 10)
                        .filter(p -> maxBudget <= 0 || p.price() <= maxBudget)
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
                            coinsPerXp,
                            supply
                    ));
                }
            }
            foundPets.sort((a, b) -> Double.compare(b.coinsPerXp(), a.coinsPerXp()));
            petFlips = foundPets;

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

                long craftCost = Math.round(totalMatCost);
                if (maxBudget > 0 && craftCost > maxBudget) continue;

                List<RawBin> matchingAh = allBinsFlat.stream()
                        .filter(b -> b.name().contains(recipe.name()))
                        .toList();

                long lowestAh = matchingAh.stream()
                        .mapToLong(RawBin::price)
                        .min()
                        .orElse(0L);

                if (lowestAh <= 0) continue;

                long targetSell = Math.round(lowestAh * 0.99);
                long tax = calculateTotalAHTax(targetSell, derpyMode);
                long netProfit = targetSell - craftCost - tax;
                double roi = (netProfit * 100.0) / craftCost;
                long weeklyDemand = recipe.bzEquivalentId().isEmpty()
                        ? matchingAh.size() * 150L
                        : bzWeeklyVolumeById.getOrDefault(recipe.bzEquivalentId(), matchingAh.size() * 150L);

                if (netProfit > 0) {
                    foundCrafts.add(new CraftFlip(
                            recipe.name(),
                            craftCost,
                            targetSell,
                            tax,
                            netProfit,
                            roi,
                            matchingAh.size(),
                            weeklyDemand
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

        // Mossy Forest Palette
        private static final int COL_BG_FOREST      = 0xEA0E1712;
        private static final int COL_BORDER_MOSS    = 0xFF3E8E41;
        private static final int COL_BORDER_DARK    = 0xFF1A3A24;
        private static final int COL_HEADER_BAR     = 0xFF182A1F;
        private static final int COL_ROW_EVEN       = 0xC8132018;
        private static final int COL_ROW_ODD        = 0xC818281E;

        // Pixel-art hanging vine palette
        private static final int VINE_SHADOW        = 0x5509140E;
        private static final int VINE_DEEP_PINE     = 0xFF1B5E3A;
        private static final int VINE_EMERALD       = 0xFF27854B;
        private static final int VINE_BRIGHT_MOSS   = 0xFF54B85B;
        private static final int VINE_LIME_TIP      = 0xFFB5E052;

        private enum Tab {
            BIN_FLIPS,
            PET_XP,
            BZ_AH
        }

        private enum SortMode {
            PROFIT("Profit"),
            DEMAND("High Demand"),
            ROI("ROI %");

            final String label;
            SortMode(String label) { this.label = label; }

            SortMode next() {
                SortMode[] vals = values();
                return vals[(this.ordinal() + 1) % vals.length];
            }
        }

        private final Screen parent;
        private Tab currentTab = Tab.BIN_FLIPS;
        private SortMode sortMode = SortMode.PROFIT;
        private int scrollOffset = 0;

        private EditBox searchBox;
        private String searchQuery = "";

        public BetterAHScreen(Screen parent) {
            super(Component.literal("BetterAH - Forest Flipper"));
            this.parent = parent;
        }

        @Override
        protected void init() {
            super.init();
            int panelW = Math.min(this.width - 20, 620);
            int panelH = Math.min(this.height - 20, 348);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;

            int btnTopY = y + 14;
            this.addRenderableWidget(Button.builder(
                    Component.literal("§aSort: §f" + this.sortMode.label),
                    btn -> {
                        this.sortMode = this.sortMode.next();
                        this.scrollOffset = 0;
                        btn.setMessage(Component.literal("§aSort: §f" + this.sortMode.label));
                    }
            ).bounds(x + panelW - 262, btnTopY, 102, 18).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal(MarketScanner.isDerpyMode() ? "§cDerpy: ON" : "§7Derpy: OFF"),
                    btn -> {
                        MarketScanner.toggleDerpyMode();
                        btn.setMessage(Component.literal(MarketScanner.isDerpyMode() ? "§cDerpy: ON" : "§7Derpy: OFF"));
                    }
            ).bounds(x + panelW - 155, btnTopY, 74, 18).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("§aRefresh"),
                    btn -> MarketScanner.refreshAsync()
            ).bounds(x + panelW - 76, btnTopY, 66, 18).build());

            int tabY = y + 44;
            this.addRenderableWidget(Button.builder(
                    Component.literal("§aBIN Flips"),
                    btn -> { this.currentTab = Tab.BIN_FLIPS; this.scrollOffset = 0; }
            ).bounds(x + 12, tabY, 85, 20).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("§aPet XP"),
                    btn -> { this.currentTab = Tab.PET_XP; this.scrollOffset = 0; }
            ).bounds(x + 101, tabY, 75, 20).build());

            this.addRenderableWidget(Button.builder(
                    Component.literal("§aBZ -> AH Craft"),
                    btn -> { this.currentTab = Tab.BZ_AH; this.scrollOffset = 0; }
            ).bounds(x + 180, tabY, 100, 20).build());

            int searchX = x + 288;
            int searchW = Math.max(80, panelW - 300);
            this.searchBox = new EditBox(this.font, searchX, tabY + 1, searchW, 18, Component.literal("Search"));
            this.searchBox.setMaxLength(50);
            this.searchBox.setValue(this.searchQuery);
            this.searchBox.setResponder(val -> {
                this.searchQuery = val;
                this.scrollOffset = 0;
            });
            this.addRenderableWidget(this.searchBox);
        }

        private List<BinFlip> getFilteredBinFlips() {
            String q = this.searchQuery.trim().toLowerCase(Locale.ROOT);
            List<BinFlip> result = new ArrayList<>();
            for (BinFlip item : MarketScanner.getBinFlips()) {
                if (this.sortMode == SortMode.DEMAND && item.activeSupply() < 5) {
                    continue;
                }
                if (!q.isEmpty()) {
                    boolean matchName = item.name().toLowerCase(Locale.ROOT).contains(q);
                    boolean matchTags = item.tags().toLowerCase(Locale.ROOT).contains(q);
                    if (!matchName && !matchTags) continue;
                }
                result.add(item);
            }

            switch (this.sortMode) {
                case DEMAND -> result.sort(Comparator.comparingLong(BinFlip::demandScore).reversed()
                        .thenComparing(Comparator.comparingLong(BinFlip::profit).reversed()));
                case ROI -> result.sort(Comparator.comparingDouble(BinFlip::roi).reversed());
                case PROFIT -> result.sort(Comparator.comparingLong(BinFlip::profit).reversed());
            }
            return result;
        }

        private List<PetFlip> getFilteredPetFlips() {
            String q = this.searchQuery.trim().toLowerCase(Locale.ROOT);
            List<PetFlip> result = new ArrayList<>();
            for (PetFlip pet : MarketScanner.getPetFlips()) {
                if (this.sortMode == SortMode.DEMAND && pet.activeSupply() < 4) {
                    continue;
                }
                if (!q.isEmpty() && !pet.displayName().toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
                result.add(pet);
            }

            switch (this.sortMode) {
                case DEMAND -> result.sort(Comparator.comparingInt(PetFlip::activeSupply).reversed()
                        .thenComparing(Comparator.comparingDouble(PetFlip::coinsPerXp).reversed()));
                case ROI -> result.sort(Comparator.comparingDouble(PetFlip::coinsPerXp).reversed());
                case PROFIT -> result.sort(Comparator.comparingLong(PetFlip::profit).reversed());
            }
            return result;
        }

        private List<CraftFlip> getFilteredCraftFlips() {
            String q = this.searchQuery.trim().toLowerCase(Locale.ROOT);
            List<CraftFlip> result = new ArrayList<>();
            for (CraftFlip craft : MarketScanner.getCraftFlips()) {
                if (!q.isEmpty() && !craft.name().toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
                result.add(craft);
            }

            switch (this.sortMode) {
                case DEMAND -> result.sort(Comparator.comparingLong(CraftFlip::weeklyDemand).reversed());
                case ROI -> result.sort(Comparator.comparingDouble(CraftFlip::roi).reversed());
                case PROFIT -> result.sort(Comparator.comparingLong(CraftFlip::profit).reversed());
            }
            return result;
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            // Minecraft 26.2 already blurs before extractRenderState; only draw a subtle dim overlay here
            graphics.fill(0, 0, this.width, this.height, 0x88000000);

            int panelW = Math.min(this.width - 20, 620);
            int panelH = Math.min(this.height - 20, 348);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;

            // Deep mossy forest panel + double moss border
            graphics.fill(x, y, x + panelW, y + panelH, COL_BG_FOREST);
            graphics.fill(x, y, x + panelW, y + 2, COL_BORDER_MOSS);
            graphics.fill(x, y + panelH - 2, x + panelW, y + panelH, COL_BORDER_DARK);
            graphics.fill(x, y, x + 2, y + panelH, COL_BORDER_DARK);
            graphics.fill(x + panelW - 2, y, x + panelW, y + panelH, COL_BORDER_DARK);

            // Pixel-art hanging moss & forest vines across top canopy
            renderMossyVines(graphics, x + 2, y + 2, panelW - 4);

            String budgetText = MarketScanner.getMaxBudget() > 0
                    ? " §8| §aCap: §f" + MarketScanner.formatCoins(MarketScanner.getMaxBudget())
                    : "";
            graphics.text(this.font, "§a§lBetterAH §2- §aForest Flipper" + budgetText, x + 12, y + 16, 0xFFFFFFFF);
            graphics.text(this.font, "§2Updated: §a" + MarketScanner.getLastUpdated() + " §8| §7" + MarketScanner.getStatusMessage(), x + 12, y + 28, 0xFFAAAAAA);

            int listY = y + 70;
            graphics.fill(x + 12, listY, x + panelW - 12, listY + 16, COL_HEADER_BAR);
            graphics.fill(x + 12, listY + 15, x + panelW - 12, listY + 16, COL_BORDER_MOSS);

            int rowStartY = listY + 18;
            int rowHeight = 16;
            int maxVisible = Math.max(1, (panelH - 100) / rowHeight);

            // Responsive column X positions so everything fits cleanly at any GUI scale
            int colName = x + 16;
            int col1 = x + (int) (panelW * 0.35);
            int col2 = x + (int) (panelW * 0.45);
            int col3 = x + (int) (panelW * 0.55);
            int col4 = x + (int) (panelW * 0.65);
            int col5 = x + (int) (panelW * 0.81);
            int col6 = x + (int) (panelW * 0.90);

            if (this.currentTab == Tab.BIN_FLIPS) {
                graphics.text(this.font, "§aItem (Click to inspect)", colName, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aBuy", col1, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aSell", col2, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aTax", col3, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aProfit (ROI)", col4, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§2Supply", col5, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aMods", col6, listY + 4, 0xFFFFFFFF);

                List<BinFlip> list = getFilteredBinFlips();
                clampScroll(list.size(), maxVisible);
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);

                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    BinFlip item = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? COL_ROW_EVEN : COL_ROW_ODD);
                    graphics.text(this.font, trim(item.name(), 27), colName, ry + 4, 0xFFE6F5EA);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(item.buyPrice()), col1, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(item.sellPrice()), col2, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§c-" + MarketScanner.formatCoins(item.tax()), col3, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, String.format("§a+%s §2(%.0f%%)", MarketScanner.formatCoins(item.profit()), item.roi()), col4, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§a" + item.activeSupply() + " AH", col5, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§2" + trim(item.tags(), 8), col6, ry + 4, 0xFFFFFFFF);
                }
            } else if (this.currentTab == Tab.PET_XP) {
                graphics.text(this.font, "§aPet (Click Lvl 1)", colName, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aLvl 1", col1, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aLvl 100", col2, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aTax", col3, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aMargin", col4, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§2Supply", col5, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aC/XP", col6, listY + 4, 0xFFFFFFFF);

                List<PetFlip> list = getFilteredPetFlips();
                clampScroll(list.size(), maxVisible);
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);

                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    PetFlip pet = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? COL_ROW_EVEN : COL_ROW_ODD);
                    graphics.text(this.font, trim(pet.displayName(), 27), colName, ry + 4, 0xFFE6F5EA);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(pet.lvl1Buy()), col1, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(pet.lvl100Sell()), col2, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§c-" + MarketScanner.formatCoins(pet.tax()), col3, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§a+" + MarketScanner.formatCoins(pet.profit()), col4, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§a" + pet.activeSupply() + " AH", col5, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, String.format("§2%.2f", pet.coinsPerXp()), col6, ry + 4, 0xFFFFFFFF);
                }
            } else if (this.currentTab == Tab.BZ_AH) {
                graphics.text(this.font, "§aCraftable Item", colName, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aBZ Cost", col1, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aAH LBIN", col2, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aTax", col3, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§aProfit (ROI)", col4, listY + 4, 0xFFFFFFFF);
                graphics.text(this.font, "§27d Vol", col5, listY + 4, 0xFFFFFFFF);

                List<CraftFlip> list = getFilteredCraftFlips();
                clampScroll(list.size(), maxVisible);
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), x + 18, rowStartY + 8);

                for (int i = 0; i < maxVisible && (i + scrollOffset) < list.size(); i++) {
                    CraftFlip craft = list.get(i + scrollOffset);
                    int ry = rowStartY + i * rowHeight;
                    graphics.fill(x + 12, ry, x + panelW - 12, ry + rowHeight - 1, (i % 2 == 0) ? COL_ROW_EVEN : COL_ROW_ODD);
                    graphics.text(this.font, trim(craft.name(), 27), colName, ry + 4, 0xFFE6F5EA);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(craft.craftCost()), col1, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§f" + MarketScanner.formatCoins(craft.sellPrice()), col2, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§c-" + MarketScanner.formatCoins(craft.tax()), col3, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, String.format("§a+%s §2(%.0f%%)", MarketScanner.formatCoins(craft.profit()), craft.roi()), col4, ry + 4, 0xFFFFFFFF);
                    graphics.text(this.font, "§a" + MarketScanner.formatCompactCount(craft.weeklyDemand()), col5, ry + 4, 0xFFFFFFFF);
                }
            }

            super.extractRenderState(graphics, mouseX, mouseY, delta);

            if (this.searchBox != null && this.searchQuery.isEmpty() && !this.searchBox.isFocused()) {
                graphics.text(this.font, "§2Search item, pet, or tag...", this.searchBox.getX() + 5, this.searchBox.getY() + 5, 0xFF6BA378);
            }
        }

        private void renderMossyVines(GuiGraphicsExtractor graphics, int startX, int startY, int width) {
            int step = 4;
            int cols = width / step;
            for (int c = 0; c < cols; c++) {
                int vx = startX + c * step;
                int wave = (int) (Math.sin(c * 0.42) * 4 + Math.cos(c * 0.95) * 3 + ((c * 7) % 5));
                int len = Math.max(4, 7 + wave);

                graphics.fill(vx, startY, vx + step, startY + len + 3, VINE_SHADOW);
                graphics.fill(vx, startY, vx + step, startY + Math.max(3, len - 2), VINE_DEEP_PINE);

                if (c % 2 == 0 || len > 8) {
                    graphics.fill(vx, startY + 2, vx + step, startY + len, VINE_EMERALD);
                }

                if (len >= 10) {
                    graphics.fill(vx + 1, startY + 4, vx + step - 1, startY + len, VINE_BRIGHT_MOSS);
                    graphics.fill(vx + 1, startY + len - 2, vx + step - 1, startY + len + 1, VINE_LIME_TIP);
                }
            }
        }

        private void clampScroll(int listSize, int maxVisible) {
            int maxOffset = Math.max(0, listSize - maxVisible);
            if (this.scrollOffset > maxOffset) {
                this.scrollOffset = maxOffset;
            }
        }

        private void renderEmptyHintIfNeeded(GuiGraphicsExtractor graphics, boolean isEmpty, int x, int y) {
            if (isEmpty) {
                String msg;
                if (MarketScanner.isFetching()) {
                    msg = "§aScanning Hypixel API pages, please wait...";
                } else if (!this.searchQuery.isBlank() || this.sortMode == SortMode.DEMAND) {
                    msg = "§7No matching high-demand flips for current search/filter. Clear search or switch Sort mode.";
                } else {
                    msg = "§7No matching flips found. Click §aRefresh §7or run §f/bah reset§7.";
                }
                graphics.text(this.font, msg, x, y, 0xFFCCCCCC);
            }
        }

        private String trim(String text, int maxLen) {
            return text.length() <= maxLen ? text : text.substring(0, maxLen - 2) + "..";
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
            if (super.mouseClicked(event, doubled)) {
                return true;
            }

            double mouseX = event.x();
            double mouseY = event.y();

            int panelW = Math.min(this.width - 20, 620);
            int panelH = Math.min(this.height - 20, 348);
            int x = (this.width - panelW) / 2;
            int y = (this.height - panelH) / 2;
            int rowStartY = y + 88;
            int rowHeight = 16;

            if (mouseX >= x + 12 && mouseX <= x + panelW - 12 && mouseY >= rowStartY && mouseY <= y + panelH - 10) {
                int clickedIdx = (int) ((mouseY - rowStartY) / rowHeight) + scrollOffset;
                String targetUuid = null;

                if (this.currentTab == Tab.BIN_FLIPS) {
                    List<BinFlip> list = getFilteredBinFlips();
                    if (clickedIdx >= 0 && clickedIdx < list.size()) {
                        targetUuid = list.get(clickedIdx).uuid();
                    }
                } else if (this.currentTab == Tab.PET_XP) {
                    List<PetFlip> list = getFilteredPetFlips();
                    if (clickedIdx >= 0 && clickedIdx < list.size()) {
                        targetUuid = list.get(clickedIdx).uuid();
                    }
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
                case BIN_FLIPS -> getFilteredBinFlips().size();
                case PET_XP -> getFilteredPetFlips().size();
                case BZ_AH -> getFilteredCraftFlips().size();
            };

            int panelH = Math.min(this.height - 20, 348);
            int maxVisible = Math.max(1, (panelH - 100) / 16);

            if (verticalAmount < 0 && scrollOffset + maxVisible < size) {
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

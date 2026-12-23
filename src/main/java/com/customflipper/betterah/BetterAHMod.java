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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BetterAHMod implements ClientModInitializer {

    public static final String MOD_ID = "betterah";

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(
                ClientCommands.literal("bah")
                    .executes(context -> {
                        Minecraft.getInstance().execute(() -> openDashboard(null));
                        return 1;
                    })
                    .then(ClientCommands.argument("budget", StringArgumentType.word())
                        .executes(context -> {
                            String raw = StringArgumentType.getString(context, "budget");
                            Minecraft.getInstance().execute(() -> openDashboard(raw));
                            return 1;
                        })
                    )
            );
        });
    }

    private void openDashboard(String budgetArg) {
        if (budgetArg != null && !budgetArg.isBlank()) {
            if (budgetArg.equalsIgnoreCase("reset") || budgetArg.equalsIgnoreCase("all")) {
                MarketScanner.maxBudget = Long.MAX_VALUE;
            } else {
                long parsed = MarketScanner.parseShortNumber(budgetArg);
                if (parsed > 0) {
                    MarketScanner.maxBudget = parsed;
                }
            }
        }

        Minecraft client = Minecraft.getInstance();
        client.gui.setScreen(new BetterAHScreen());

        if (MarketScanner.binFlips.isEmpty() && !MarketScanner.isLoading) {
            MarketScanner.refreshMarketData();
        }
    }

    public static class BinFlip {
        public final String uuid;
        public final String itemName;
        public final String tier;
        public final long buyPrice;
        public final long targetSellPrice;
        public final long netProfit;
        public final double roiPercent;
        public final List<String> modifiers;

        public BinFlip(String uuid, String itemName, String tier, long buyPrice, long targetSellPrice, long netProfit, double roiPercent, List<String> modifiers) {
            this.uuid = uuid;
            this.itemName = itemName;
            this.tier = tier;
            this.buyPrice = buyPrice;
            this.targetSellPrice = targetSellPrice;
            this.netProfit = netProfit;
            this.roiPercent = roiPercent;
            this.modifiers = modifiers;
        }
    }

    public static class PetFlip {
        public final String uuid;
        public final String petName;
        public final String rarity;
        public final int currentLevel;
        public final long lowBuyPrice;
        public final long lvl100SellPrice;
        public final long netProfit;
        public final double coinsPerXp;

        public PetFlip(String uuid, String petName, String rarity, int currentLevel, long lowBuyPrice, long lvl100SellPrice, long netProfit, double coinsPerXp) {
            this.uuid = uuid;
            this.petName = petName;
            this.rarity = rarity;
            this.currentLevel = currentLevel;
            this.lowBuyPrice = lowBuyPrice;
            this.lvl100SellPrice = lvl100SellPrice;
            this.netProfit = netProfit;
            this.coinsPerXp = coinsPerXp;
        }
    }

    public static class CraftFlip {
        public final String resultName;
        public final String recipeSummary;
        public final long craftCost;
        public final long lowestBin;
        public final long netProfit;
        public final double roiPercent;

        public CraftFlip(String resultName, String recipeSummary, long craftCost, long lowestBin, long netProfit, double roiPercent) {
            this.resultName = resultName;
            this.recipeSummary = recipeSummary;
            this.craftCost = craftCost;
            this.lowestBin = lowestBin;
            this.netProfit = netProfit;
            this.roiPercent = roiPercent;
        }
    }

    public static class MarketScanner {
        private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

        private static final String API_BASE = "https://" + "api.hypixel.net/v2/skyblock/";
        private static final Pattern COLOR_PATTERN = Pattern.compile("§[0-9a-fk-orA-FK-OR]");
        private static final Pattern STAR_PATTERN = Pattern.compile("✪+");
        private static final Pattern PET_PATTERN = Pattern.compile("^\\[Lvl (\\d+)\\] (.+)$");

        public static boolean isLoading = false;
        public static boolean derpyActive = false;
        public static long maxBudget = Long.MAX_VALUE;
        public static String statusText = "Click Refresh to scan Hypixel v2 API";

        public static List<BinFlip> binFlips = new ArrayList<>();
        public static List<PetFlip> petFlips = new ArrayList<>();
        public static List<CraftFlip> craftFlips = new ArrayList<>();

        private record RawAuction(
            String uuid,
            String cleanName,
            String baseKey,
            String tier,
            long price,
            String lore,
            List<String> modifiers,
            boolean isPet,
            String petSpecies,
            int petLevel
        ) {}

        private record CraftRecipe(String displayName, String ahKey, Map<String, Integer> materials) {}

        private static final List<CraftRecipe> CRAFT_RECIPES = List.of(
            new CraftRecipe("Aspect of the End", "ASPECT OF THE END", Map.of("ENCHANTED_EYE_OF_ENDER", 32, "ENCHANTED_DIAMOND", 1)),
            new CraftRecipe("Treecapitator", "TREECAPITATOR", Map.of("ENCHANTED_OBSIDIAN", 512)),
            new CraftRecipe("Super Compactor 3000", "SUPER COMPACTOR 3000", Map.of("ENCHANTED_COBBLESTONE", 448, "ENCHANTED_REDSTONE_BLOCK", 1)),
            new CraftRecipe("Enchanted Lava Bucket", "ENCHANTED LAVA BUCKET", Map.of("ENCHANTED_COAL_BLOCK", 2, "ENCHANTED_IRON", 3)),
            new CraftRecipe("Juju Shortbow", "JUJU SHORTBOW", Map.of("ENCHANTED_STRING", 192, "ENCHANTED_EYE_OF_ENDER", 32, "ENCHANTED_QUARTZ_BLOCK", 32, "NULL_OVOID", 32))
        );

        public static long calculateListingFee(long sellPrice) {
            if (sellPrice < 10_000_000L) return Math.round(sellPrice * 0.01);
            if (sellPrice < 100_000_000L) return Math.round(sellPrice * 0.02);
            return Math.round(sellPrice * 0.025);
        }

        public static long calculateClaimTax(long sellPrice) {
            if (sellPrice <= 1_000_000L) return 0L;
            double rate = derpyActive ? 0.04 : 0.01;
            return Math.round(sellPrice * rate);
        }

        public static long calculateTotalTax(long sellPrice) {
            return calculateListingFee(sellPrice) + calculateClaimTax(sellPrice);
        }

        public static double getRarityXpMultiplier(String tier) {
            return switch (tier.toUpperCase(Locale.ROOT)) {
                case "UNCOMMON" -> 1.15;
                case "RARE" -> 1.35;
                case "EPIC" -> 1.65;
                case "LEGENDARY", "MYTHIC" -> 2.00;
                default -> 1.00;
            };
        }

        public static void refreshMarketData() {
            if (isLoading) return;
            isLoading = true;
            statusText = "Fetching Bazaar & Auction House pages...";

            CompletableFuture<Map<String, Double>> bazaarFuture = fetchBazaarBuyOrders();
            CompletableFuture<List<RawAuction>> auctionsFuture = fetchAllBinAuctions();

            bazaarFuture.thenCombine(auctionsFuture, (bazaarPrices, rawAuctions) -> {
                processFlips(bazaarPrices, rawAuctions);
                return null;
            }).exceptionally(ex -> {
                isLoading = false;
                statusText = "API Error: " + ex.getMessage();
                return null;
            });
        }

        private static CompletableFuture<Map<String, Double>> fetchBazaarBuyOrders() {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "bazaar"))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

            return HTTP_CLIENT.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenApply(res -> {
                    Map<String, Double> prices = new HashMap<>();
                    JsonObject root = JsonParser.parseString(res.body()).getAsJsonObject();
                    if (!root.has("products")) return prices;
                    JsonObject products = root.getAsJsonObject("products");
                    for (String key : products.keySet()) {
                        JsonObject prod = products.getAsJsonObject(key);
                        JsonArray sellSummary = prod.getAsJsonArray("sell_summary");
                        if (sellSummary != null && !sellSummary.isEmpty()) {
                            prices.put(key, sellSummary.get(0).getAsJsonObject().get("pricePerUnit").getAsDouble());
                        } else if (prod.has("quick_status")) {
                            prices.put(key, prod.getAsJsonObject("quick_status").get("sellPrice").getAsDouble());
                        }
                    }
                    return prices;
                });
        }

        private static CompletableFuture<List<RawAuction>> fetchAllBinAuctions() {
            HttpRequest page0Req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "auctions?page=0"))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

            return HTTP_CLIENT.sendAsync(page0Req, HttpResponse.BodyHandlers.ofString())
                .thenCompose(res -> {
                    JsonObject firstPage = JsonParser.parseString(res.body()).getAsJsonObject();
                    int totalPages = firstPage.has("totalPages") ? firstPage.get("totalPages").getAsInt() : 1;
                    int pagesToScan = Math.min(totalPages, 25);

                    List<CompletableFuture<List<RawAuction>>> pageFutures = new ArrayList<>();
                    pageFutures.add(CompletableFuture.completedFuture(parseAuctionPage(firstPage)));

                    for (int p = 1; p < pagesToScan; p++) {
                        HttpRequest pageReq = HttpRequest.newBuilder()
                            .uri(URI.create(API_BASE + "auctions?page=" + p))
                            .timeout(Duration.ofSeconds(15))
                            .GET()
                            .build();
                        pageFutures.add(
                            HTTP_CLIENT.sendAsync(pageReq, HttpResponse.BodyHandlers.ofString())
                                .thenApply(r -> parseAuctionPage(JsonParser.parseString(r.body()).getAsJsonObject()))
                                .exceptionally(e -> Collections.emptyList())
                        );
                    }

                    return CompletableFuture.allOf(pageFutures.toArray(new CompletableFuture[0]))
                        .thenApply(v -> {
                            List<RawAuction> combined = new ArrayList<>();
                            for (CompletableFuture<List<RawAuction>> f : pageFutures) {
                                combined.addAll(f.join());
                            }
                            return combined;
                        });
                });
        }

        private static List<RawAuction> parseAuctionPage(JsonObject pageObj) {
            List<RawAuction> list = new ArrayList<>();
            if (!pageObj.has("auctions")) return list;
            JsonArray arr = pageObj.getAsJsonArray("auctions");
            for (JsonElement el : arr) {
                JsonObject auc = el.getAsJsonObject();
                if (!auc.has("bin") || !auc.get("bin").getAsBoolean()) continue;
                if (auc.has("claimed") && auc.get("claimed").getAsBoolean()) continue;

                String uuid = auc.get("uuid").getAsString();
                String rawName = auc.get("item_name").getAsString();
                String cleanName = stripFormatting(rawName);
                String tier = auc.has("tier") ? auc.get("tier").getAsString() : "COMMON";
                long price = auc.get("starting_bid").getAsLong();
                String lore = auc.has("item_lore") ? stripFormatting(auc.get("item_lore").getAsString()) : "";

                if (cleanName.contains("Skin") || cleanName.contains("Dye") || cleanName.contains("Rune")) continue;

                Matcher petMatcher = PET_PATTERN.matcher(cleanName);
                if (petMatcher.matches()) {
                    int lvl = Integer.parseInt(petMatcher.group(1));
                    String species = petMatcher.group(2).trim();
                    list.add(new RawAuction(uuid, cleanName, species.toUpperCase(Locale.ROOT), tier, price, lore, List.of(), true, species, lvl));
                } else {
                    String baseKey = normalizeItemKey(cleanName);
                    List<String> mods = detectModifiers(rawName, lore);
                    list.add(new RawAuction(uuid, cleanName, baseKey, tier, price, lore, mods, false, "", 0));
                }
            }
            return list;
        }

        private static void processFlips(Map<String, Double> bazaarPrices, List<RawAuction> allAuctions) {
            Map<String, List<RawAuction>> groupedItems = new HashMap<>();
            Map<String, List<RawAuction>> groupedPets = new HashMap<>();

            for (RawAuction auc : allAuctions) {
                if (auc.isPet()) {
                    String petKey = auc.petSpecies().toUpperCase(Locale.ROOT) + "|" + auc.tier().toUpperCase(Locale.ROOT);
                    groupedPets.computeIfAbsent(petKey, k -> new ArrayList<>()).add(auc);
                } else {
                    groupedItems.computeIfAbsent(auc.baseKey(), k -> new ArrayList<>()).add(auc);
                }
            }

            List<BinFlip> foundBins = new ArrayList<>();
            Map<String, Long> cleanLbinMap = new HashMap<>();

            for (Map.Entry<String, List<RawAuction>> entry : groupedItems.entrySet()) {
                List<RawAuction> listings = entry.getValue();
                listings.sort(Comparator.comparingLong(RawAuction::price));
                cleanLbinMap.put(entry.getKey(), listings.get(0).price());

                if (listings.size() < 3) continue;

                RawAuction lowest = listings.get(0);
                if (lowest.price() > maxBudget || lowest.price() < 100_000L) continue;

                long secondLbin = listings.get(1).price();
                long thirdLbin = listings.get(2).price();
                if (thirdLbin > secondLbin * 1.35) continue;

                long targetSell = secondLbin - 1_000L;
                long totalTax = calculateTotalTax(targetSell);
                long netProfit = targetSell - lowest.price() - totalTax;
                double roi = (netProfit * 100.0) / lowest.price();

                if (netProfit >= 150_000L && roi >= 4.0) {
                    foundBins.add(new BinFlip(
                        lowest.uuid(),
                        lowest.cleanName(),
                        lowest.tier(),
                        lowest.price(),
                        targetSell,
                        netProfit,
                        roi,
                        lowest.modifiers()
                    ));
                }
            }
            foundBins.sort((a, b) -> Long.compare(b.netProfit, a.netProfit));

            List<PetFlip> foundPets = new ArrayList<>();
            for (Map.Entry<String, List<RawAuction>> entry : groupedPets.entrySet()) {
                List<RawAuction> pets = entry.getValue();
                RawAuction cheapestLow = null;
                long minLvl100Price = Long.MAX_VALUE;

                for (RawAuction p : pets) {
                    if (p.petLevel() <= 10 && p.price() <= maxBudget) {
                        if (cheapestLow == null || p.price() < cheapestLow.price()) {
                            cheapestLow = p;
                        }
                    } else if (p.petLevel() == 100) {
                        if (p.price() < minLvl100Price) {
                            minLvl100Price = p.price();
                        }
                    }
                }

                if (cheapestLow != null && minLvl100Price < Long.MAX_VALUE) {
                    long targetSell = minLvl100Price - 5_000L;
                    long netProfit = targetSell - cheapestLow.price() - calculateTotalTax(targetSell);
                    double xpNeeded = 12_676_000.0 * getRarityXpMultiplier(cheapestLow.tier());
                    double coinsPerXp = netProfit / xpNeeded;

                    if (netProfit >= 500_000L && coinsPerXp > 0) {
                        foundPets.add(new PetFlip(
                            cheapestLow.uuid(),
                            cheapestLow.petSpecies(),
                            cheapestLow.tier(),
                            cheapestLow.petLevel(),
                            cheapestLow.price(),
                            targetSell,
                            netProfit,
                            coinsPerXp
                        ));
                    }
                }
            }
            foundPets.sort((a, b) -> Double.compare(b.coinsPerXp, a.coinsPerXp));

            List<CraftFlip> foundCrafts = new ArrayList<>();
            for (CraftRecipe recipe : CRAFT_RECIPES) {
                Long lbin = cleanLbinMap.get(recipe.ahKey());
                if (lbin == null) continue;

                double totalMatCost = 0.0;
                boolean missingMat = false;
                List<String> matParts = new ArrayList<>();

                for (Map.Entry<String, Integer> mat : recipe.materials().entrySet()) {
                    Double unitPrice = bazaarPrices.get(mat.getKey());
                    if (unitPrice == null || unitPrice <= 0) {
                        missingMat = true;
                        break;
                    }
                    totalMatCost += unitPrice * mat.getValue();
                    matParts.add(mat.getValue() + "x " + mat.getKey().replace("ENCHANTED_", "E."));
                }

                if (missingMat) continue;
                long craftCost = Math.round(totalMatCost);
                if (craftCost > maxBudget) continue;

                long targetSell = lbin - 1_000L;
                long netProfit = targetSell - craftCost - calculateTotalTax(targetSell);
                double roi = (netProfit * 100.0) / craftCost;

                if (netProfit > 50_000L) {
                    foundCrafts.add(new CraftFlip(
                        recipe.displayName(),
                        String.join(", ", matParts),
                        craftCost,
                        lbin,
                        netProfit,
                        roi
                    ));
                }
            }
            foundCrafts.sort((a, b) -> Long.compare(b.netProfit, a.netProfit));

            binFlips = foundBins;
            petFlips = foundPets;
            craftFlips = foundCrafts;
            isLoading = false;
            statusText = String.format(
                "Scanned %,d BINs | Found %d BIN, %d Pet, %d Craft flips",
                allAuctions.size(), foundBins.size(), foundPets.size(), foundCrafts.size()
            );
        }

        private static List<String> detectModifiers(String rawName, String lore) {
            List<String> mods = new ArrayList<>();
            if (rawName.contains("§k")) mods.add("Recomb");
            Matcher stars = STAR_PATTERN.matcher(rawName);
            if (stars.find()) {
                mods.add(stars.group().length() + "★");
            }
            if (lore.contains("(+40)") || lore.contains("Fuming")) mods.add("Fuming");
            if (lore.contains("Ultimate Wise V") || lore.contains("Legion V") || lore.contains("Soul Eater V") || lore.contains("Fatal Tempo")) {
                mods.add("Ult V");
            }
            if (lore.contains("Perfect ") && lore.contains(" Gemstone")) mods.add("Perf Gem");
            return mods;
        }

        private static String normalizeItemKey(String cleanName) {
            String key = cleanName.replace("✪", "").trim();
            String[] prefixes = {
                "Ancient ", "Necrotic ", "Loving ", "Giant ", "Jaded ", "Submerged ",
                "Withered ", "Fabled ", "Suspicious ", "Heroic ", "Spicy ", "Spiritual ",
                "Precise ", "Hasty ", "Auspicious ", "Heated ", "Fleet ", "Stellar ", "Mythic "
            };
            for (String p : prefixes) {
                if (key.startsWith(p)) {
                    key = key.substring(p.length());
                    break;
                }
            }
            return key.trim().toUpperCase(Locale.ROOT);
        }

        public static String stripFormatting(String input) {
            return COLOR_PATTERN.matcher(input).replaceAll("").trim();
        }

        public static String formatCoins(long amount) {
            long abs = Math.abs(amount);
            String sign = amount < 0 ? "-" : "";
            if (abs >= 1_000_000_000L) return String.format(Locale.US, "%s%.2fB", sign, abs / 1_000_000_000.0);
            if (abs >= 1_000_000L) return String.format(Locale.US, "%s%.2fM", sign, abs / 1_000_000.0);
            if (abs >= 1_000L) return String.format(Locale.US, "%s%.1fK", sign, abs / 1_000.0);
            return sign + abs;
        }

        public static long parseShortNumber(String input) {
            try {
                String s = input.trim().toLowerCase(Locale.ROOT);
                double multiplier = 1.0;
                if (s.endsWith("b")) {
                    multiplier = 1_000_000_000.0;
                    s = s.substring(0, s.length() - 1);
                } else if (s.endsWith("m")) {
                    multiplier = 1_000_000.0;
                    s = s.substring(0, s.length() - 1);
                } else if (s.endsWith("k")) {
                    multiplier = 1_000.0;
                    s = s.substring(0, s.length() - 1);
                }
                return Math.round(Double.parseDouble(s) * multiplier);
            } catch (NumberFormatException e) {
                return -1L;
            }
        }
    }

    public static class BetterAHScreen extends Screen {

        private enum Tab {
            BIN_FLIPS("Best BIN Flips"),
            PET_XP("Pet XP Levelling"),
            CRAFT_FLIPS("BZ -> AH Crafts");

            final String label;
            Tab(String label) { this.label = label; }
        }

        private Tab activeTab = Tab.BIN_FLIPS;
        private int scrollOffset = 0;

        private static final int ROW_HEIGHT = 28;
        private static final int TOP_PANEL_Y = 66;

        public BetterAHScreen() {
            super(Component.literal("BetterAH SkyBlock Flipper"));
        }

        @Override
        protected void init() {
            super.init();

            int panelWidth = Math.min(this.width - 24, 580);
            int left = (this.width - panelWidth) / 2;

            int tabWidth = 112;
            this.addRenderableWidget(Button.builder(Component.literal(Tab.BIN_FLIPS.label), b -> switchTab(Tab.BIN_FLIPS))
                .bounds(left, 36, tabWidth, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(Tab.PET_XP.label), b -> switchTab(Tab.PET_XP))
                .bounds(left + tabWidth + 4, 36, tabWidth, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(Tab.CRAFT_FLIPS.label), b -> switchTab(Tab.CRAFT_FLIPS))
                .bounds(left + (tabWidth + 4) * 2, 36, tabWidth, 20).build());

            String derpyLabel = MarketScanner.derpyActive ? "Derpy Tax: ON (4%)" : "Derpy Tax: OFF (1%)";
            this.addRenderableWidget(Button.builder(Component.literal(derpyLabel), b -> {
                MarketScanner.derpyActive = !MarketScanner.derpyActive;
                b.setMessage(Component.literal(MarketScanner.derpyActive ? "Derpy Tax: ON (4%)" : "Derpy Tax: OFF (1%)"));
                MarketScanner.refreshMarketData();
            }).bounds(left + panelWidth - 178, 36, 114, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> MarketScanner.refreshMarketData())
                .bounds(left + panelWidth - 60, 36, 60, 20).build());
        }

        private void switchTab(Tab tab) {
            this.activeTab = tab;
            this.scrollOffset = 0;
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            super.extractRenderState(graphics, mouseX, mouseY, delta);

            int panelWidth = Math.min(this.width - 24, 580);
            int left = (this.width - panelWidth) / 2;
            int right = left + panelWidth;
            int bottom = this.height - 16;

            String budgetStr = MarketScanner.maxBudget == Long.MAX_VALUE
                ? "Unlimited"
                : MarketScanner.formatCoins(MarketScanner.maxBudget);

            graphics.text(this.font, Component.literal("§6§lBetterAH §7| §fPurse Cap: §e" + budgetStr), left, 12, 0xFFFFFFFF, true);
            graphics.text(this.font, Component.literal("§7" + MarketScanner.statusText), left, 23, 0xFFCCCCCC, false);

            graphics.fill(left, TOP_PANEL_Y, right, bottom, 0x99101218);

            int visibleRows = Math.max(1, (bottom - TOP_PANEL_Y - 8) / ROW_HEIGHT);
            int y = TOP_PANEL_Y + 4;

            if (activeTab == Tab.BIN_FLIPS) {
                List<BinFlip> list = MarketScanner.binFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    BinFlip flip = list.get(i);
                    boolean hovered = mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= y && mouseY <= y + ROW_HEIGHT - 2;
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, hovered ? 0xCC263244 : 0xAA191E28);

                    String modBadge = flip.modifiers.isEmpty() ? "" : " §b[" + String.join(", ", flip.modifiers) + "]";
                    graphics.text(this.font, Component.literal("§f" + flip.itemName + " §8(" + flip.tier + ")" + modBadge), left + 10, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Buy: §e%s §7-> Sell: §e%s §7| Net Profit: §a+%s §7(§a%.1f%% ROI§7)",
                        MarketScanner.formatCoins(flip.buyPrice),
                        MarketScanner.formatCoins(flip.targetSellPrice),
                        MarketScanner.formatCoins(flip.netProfit),
                        flip.roiPercent
                    );
                    graphics.text(this.font, Component.literal(stats), left + 10, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.PET_XP) {
                List<PetFlip> list = MarketScanner.petFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    PetFlip pet = list.get(i);
                    boolean hovered = mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= y && mouseY <= y + ROW_HEIGHT - 2;
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, hovered ? 0xCC263244 : 0xAA191E28);

                    graphics.text(this.font, Component.literal("§d[Lvl " + pet.currentLevel + " -> 100] §f" + pet.petName + " §8(" + pet.rarity + ")"), left + 10, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Low: §e%s §7-> L100: §e%s §7| Net: §a+%s §7| §b%.3f Coins/XP",
                        MarketScanner.formatCoins(pet.lowBuyPrice),
                        MarketScanner.formatCoins(pet.lvl100SellPrice),
                        MarketScanner.formatCoins(pet.netProfit),
                        pet.coinsPerXp
                    );
                    graphics.text(this.font, Component.literal(stats), left + 10, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.CRAFT_FLIPS) {
                List<CraftFlip> list = MarketScanner.craftFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    CraftFlip craft = list.get(i);
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, 0xAA191E28);

                    graphics.text(this.font, Component.literal("§6" + craft.resultName + " §8(" + craft.recipeSummary + ")"), left + 10, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7BZ Craft Cost: §e%s §7-> AH LBIN: §e%s §7| Net Profit: §a+%s §7(§a%.1f%% ROI§7)",
                        MarketScanner.formatCoins(craft.craftCost),
                        MarketScanner.formatCoins(craft.lowestBin),
                        MarketScanner.formatCoins(craft.netProfit),
                        craft.roiPercent
                    );
                    graphics.text(this.font, Component.literal(stats), left + 10, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            }
        }

        private void renderEmptyHintIfNeeded(GuiGraphicsExtractor graphics, boolean isEmpty, int x, int y) {
            if (!isEmpty) return;
            String msg = MarketScanner.isLoading
                ? "§eScanning live Hypixel Auction House & Bazaar..."
                : "§7No flips matched your current purse filter. Try /bah reset or click Refresh.";
            graphics.text(this.font, Component.literal(msg), x, y, 0xFFCCCCCC, false);
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (super.mouseClicked(event, doubleClick)) {
                return true;
            }

            double mouseX = event.x();
            double mouseY = event.y();

            int panelWidth = Math.min(this.width - 24, 580);
            int left = (this.width - panelWidth) / 2;
            int right = left + panelWidth;
            int bottom = this.height - 16;

            if (mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= TOP_PANEL_Y + 4 && mouseY <= bottom) {
                int clickedIndex = scrollOffset + (int) ((mouseY - (TOP_PANEL_Y + 4)) / ROW_HEIGHT);
                String targetUuid = null;

                if (activeTab == Tab.BIN_FLIPS && clickedIndex < MarketScanner.binFlips.size()) {
                    targetUuid = MarketScanner.binFlips.get(clickedIndex).uuid;
                } else if (activeTab == Tab.PET_XP && clickedIndex < MarketScanner.petFlips.size()) {
                    targetUuid = MarketScanner.petFlips.get(clickedIndex).uuid;
                }

                if (targetUuid != null && this.minecraft != null && this.minecraft.player != null) {
                    this.minecraft.player.connection.sendCommand("viewauction " + targetUuid);
                    this.onClose();
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            int maxItems = switch (activeTab) {
                case BIN_FLIPS -> MarketScanner.binFlips.size();
                case PET_XP -> MarketScanner.petFlips.size();
                case CRAFT_FLIPS -> MarketScanner.craftFlips.size();
            };

            int bottom = this.height - 16;
            int visibleRows = Math.max(1, (bottom - TOP_PANEL_Y - 8) / ROW_HEIGHT);
            int maxScroll = Math.max(0, maxItems - visibleRows);

            if (verticalAmount < 0) {
                scrollOffset = Math.min(maxScroll, scrollOffset + 1);
            } else if (verticalAmount > 0) {
                scrollOffset = Math.max(0, scrollOffset - 1);
            }
            return true;
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }
}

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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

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

        if (MarketScanner.binFlips.isEmpty() && MarketScanner.bzFlips.isEmpty() && !MarketScanner.isLoading) {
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
        public final ItemStack icon;

        public BinFlip(String uuid, String itemName, String tier, long buyPrice, long targetSellPrice, long netProfit, double roiPercent, List<String> modifiers, ItemStack icon) {
            this.uuid = uuid;
            this.itemName = itemName;
            this.tier = tier;
            this.buyPrice = buyPrice;
            this.targetSellPrice = targetSellPrice;
            this.netProfit = netProfit;
            this.roiPercent = roiPercent;
            this.modifiers = modifiers;
            this.icon = icon;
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
        public final ItemStack icon;

        public PetFlip(String uuid, String petName, String rarity, int currentLevel, long lowBuyPrice, long lvl100SellPrice, long netProfit, double coinsPerXp, ItemStack icon) {
            this.uuid = uuid;
            this.petName = petName;
            this.rarity = rarity;
            this.currentLevel = currentLevel;
            this.lowBuyPrice = lowBuyPrice;
            this.lvl100SellPrice = lvl100SellPrice;
            this.netProfit = netProfit;
            this.coinsPerXp = coinsPerXp;
            this.icon = icon;
        }
    }

    public static class CraftFlip {
        public final String resultName;
        public final String recipeSummary;
        public final long craftCost;
        public final long lowestBin;
        public final long netProfit;
        public final double roiPercent;
        public final ItemStack icon;

        public CraftFlip(String resultName, String recipeSummary, long craftCost, long lowestBin, long netProfit, double roiPercent, ItemStack icon) {
            this.resultName = resultName;
            this.recipeSummary = recipeSummary;
            this.craftCost = craftCost;
            this.lowestBin = lowestBin;
            this.netProfit = netProfit;
            this.roiPercent = roiPercent;
            this.icon = icon;
        }
    }

    public static class BzFlip {
        public final String productId;
        public final String displayName;
        public final double buyOrderPrice;
        public final double sellOfferPrice;
        public final double netMarginPerUnit;
        public final double roiPercent;
        public final long weeklyVolume;
        public final double score;
        public final ItemStack icon;

        public BzFlip(String productId, String displayName, double buyOrderPrice, double sellOfferPrice, double netMarginPerUnit, double roiPercent, long weeklyVolume, double score, ItemStack icon) {
            this.productId = productId;
            this.displayName = displayName;
            this.buyOrderPrice = buyOrderPrice;
            this.sellOfferPrice = sellOfferPrice;
            this.netMarginPerUnit = netMarginPerUnit;
            this.roiPercent = roiPercent;
            this.weeklyVolume = weeklyVolume;
            this.score = score;
            this.icon = icon;
        }
    }

    public static class ShardHunt {
        public final String productId;
        public final String shardName;
        public final String locationAndMethod;
        public final double instaSellPrice;
        public final double sellOfferPrice;
        public final long weeklySales;
        public final ItemStack icon;

        public ShardHunt(String productId, String shardName, String locationAndMethod, double instaSellPrice, double sellOfferPrice, long weeklySales, ItemStack icon) {
            this.productId = productId;
            this.shardName = shardName;
            this.locationAndMethod = locationAndMethod;
            this.instaSellPrice = instaSellPrice;
            this.sellOfferPrice = sellOfferPrice;
            this.weeklySales = weeklySales;
            this.icon = icon;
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
        public static List<BzFlip> bzFlips = new ArrayList<>();
        public static List<ShardHunt> shardHunts = new ArrayList<>();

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

        private record BzProductData(
            String id,
            double buyOrderPrice,
            double sellOfferPrice,
            long buyMovingWeek,
            long sellMovingWeek
        ) {}

        private static final List<CraftRecipe> CRAFT_RECIPES = List.of(
            new CraftRecipe("Aspect of the End", "ASPECT OF THE END", Map.of("ENCHANTED_EYE_OF_ENDER", 32, "ENCHANTED_DIAMOND", 1)),
            new CraftRecipe("Treecapitator", "TREECAPITATOR", Map.of("ENCHANTED_OBSIDIAN", 512)),
            new CraftRecipe("Super Compactor 3000", "SUPER COMPACTOR 3000", Map.of("ENCHANTED_COBBLESTONE", 448, "ENCHANTED_REDSTONE_BLOCK", 1)),
            new CraftRecipe("Enchanted Lava Bucket", "ENCHANTED LAVA BUCKET", Map.of("ENCHANTED_COAL_BLOCK", 2, "ENCHANTED_IRON", 3)),
            new CraftRecipe("Juju Shortbow", "JUJU SHORTBOW", Map.of("ENCHANTED_STRING", 192, "ENCHANTED_EYE_OF_ENDER", 32, "ENCHANTED_QUARTZ_BLOCK", 32, "NULL_OVOID", 32))
        );

        private static final Map<String, String> SHARD_GUIDE_MAP = Map.ofEntries(
            Map.entry("SHARD_OBSIDIAN_DEFENDER", "Dragon's Nest | Huntax + Pocket Black Hole"),
            Map.entry("SHARD_TREASURE_HOARDER", "Dwarven Mines | Huntax + Black Hole"),
            Map.entry("SHARD_BAMBOO_LEAF", "Galatea Waterfall Cave | Feed Pandas Bamboo"),
            Map.entry("SHARD_HIDDEN_LEAF", "Galatea Forest | Huntax / Shulker Traps"),
            Map.entry("SHARD_HIDEONLEAF", "Galatea Forest | Huntax / Shulker Traps"),
            Map.entry("SHARD_LAPIS_ZOMBIE", "Deep Caverns | Huntax + Black Hole / Salts"),
            Map.entry("SHARD_MINOR_ZOMBIE", "Diamond Reserve | Huntax + Black Hole"),
            Map.entry("SHARD_NIGHT_SQUID", "Park Rain / Night Fishing | Net / Salts"),
            Map.entry("SHARD_LUMI_SQUID", "Galatea Squid Cave | Throw Net"),
            Map.entry("SHARD_STAR_SENTRY", "Dwarven Mines | Star Sentry + Salts"),
            Map.entry("SHARD_GLACITE_WALKER", "Great Ice Wall | Huntax + Black Hole"),
            Map.entry("SHARD_GHOST", "The Mist | Huntax / Salts"),
            Map.entry("SHARD_MOSSY_BIT", "Agatha's Lake | Click Mossy Bits"),
            Map.entry("SHARD_INVISIBUG", "Galatea | Net / Black Hole"),
            Map.entry("SHARD_LAVA_FLAME", "Crimson Isle | Huntax + Black Hole")
        );

        public static ItemStack resolveIconStack(String nameOrId, boolean isPet, boolean isShard) {
            String u = nameOrId.toUpperCase(Locale.ROOT);
            if (isShard || u.contains("SHARD")) {
                if (u.contains("LUMI") || u.contains("PRISMARINE") || u.contains("SQUID")) return new ItemStack(Items.PRISMARINE_CRYSTALS);
                if (u.contains("LEAF") || u.contains("MOSS") || u.contains("BAMBOO")) return new ItemStack(Items.BAMBOO);
                if (u.contains("LAVA") || u.contains("FLAME") || u.contains("BLAZE")) return new ItemStack(Items.BLAZE_POWDER);
                return new ItemStack(Items.PRISMARINE_SHARD);
            }
            if (isPet) {
                if (u.contains("DRAGON")) return new ItemStack(Items.DRAGON_EGG);
                if (u.contains("WOLF") || u.contains("HOUND")) return new ItemStack(Items.BONE);
                if (u.contains("YETI") || u.contains("BEAR")) return new ItemStack(Items.SNOWBALL);
                if (u.contains("SQUID") || u.contains("DOLPHIN") || u.contains("WHALE")) return new ItemStack(Items.COD);
                if (u.contains("ENDERMAN") || u.contains("ENDERMITE")) return new ItemStack(Items.ENDER_PEARL);
                if (u.contains("SHEEP")) return new ItemStack(Items.WHITE_WOOL);
                if (u.contains("LION") || u.contains("TIGER") || u.contains("BLACK CAT") || u.contains("OCELOT")) return new ItemStack(Items.OCELOT_SPAWN_EGG);
                return new ItemStack(Items.WOLF_SPAWN_EGG);
            }
            if (u.contains("HELMET") || u.contains("MASK") || u.contains("CROWN") || u.contains("GOGGLES") || u.contains("HOOD")) {
                if (u.contains("DIAMOND") || u.contains("PERFECT")) return new ItemStack(Items.DIAMOND_HELMET);
                if (u.contains("GOLD") || u.contains("DIVAN") || u.contains("CROWN")) return new ItemStack(Items.GOLDEN_HELMET);
                if (u.contains("IRON") || u.contains("REAPER")) return new ItemStack(Items.IRON_HELMET);
                return new ItemStack(Items.NETHERITE_HELMET);
            }
            if (u.contains("CHESTPLATE") || u.contains("TUNIC") || u.contains("JACKET")) {
                if (u.contains("DIAMOND") || u.contains("PERFECT")) return new ItemStack(Items.DIAMOND_CHESTPLATE);
                if (u.contains("GOLD") || u.contains("DIVAN")) return new ItemStack(Items.GOLDEN_CHESTPLATE);
                if (u.contains("IRON")) return new ItemStack(Items.IRON_CHESTPLATE);
                return new ItemStack(Items.NETHERITE_CHESTPLATE);
            }
            if (u.contains("LEGGINGS") || u.contains("PANTS") || u.contains("TROUSERS")) {
                if (u.contains("DIAMOND") || u.contains("PERFECT")) return new ItemStack(Items.DIAMOND_LEGGINGS);
                if (u.contains("GOLD") || u.contains("DIVAN")) return new ItemStack(Items.GOLDEN_LEGGINGS);
                if (u.contains("IRON")) return new ItemStack(Items.IRON_LEGGINGS);
                return new ItemStack(Items.NETHERITE_LEGGINGS);
            }
            if (u.contains("BOOTS") || u.contains("SHOES") || u.contains("SANDALS")) {
                if (u.contains("DIAMOND") || u.contains("PERFECT")) return new ItemStack(Items.DIAMOND_BOOTS);
                if (u.contains("GOLD") || u.contains("DIVAN")) return new ItemStack(Items.GOLDEN_BOOTS);
                if (u.contains("IRON")) return new ItemStack(Items.IRON_BOOTS);
                return new ItemStack(Items.NETHERITE_BOOTS);
            }
            if (u.contains("SWORD") || u.contains("BLADE") || u.contains("DAGGER") || u.contains("HYPERION") || u.contains("VALKYRIE") || u.contains("ASTRAEA") || u.contains("SCYLLA") || u.contains("ASPECT OF THE") || u.contains("CLAYMORE") || u.contains("KATANA")) {
                if (u.contains("GOLD") || u.contains("MIDAS")) return new ItemStack(Items.GOLDEN_SWORD);
                if (u.contains("DIAMOND") || u.contains("ASPECT OF THE")) return new ItemStack(Items.DIAMOND_SWORD);
                return new ItemStack(Items.IRON_SWORD);
            }
            if (u.contains("BOW") || u.contains("JUJU") || u.contains("TERMINATOR")) return new ItemStack(Items.BOW);
            if (u.contains("WAND") || u.contains("SCEPTRE") || u.contains("STAFF") || u.contains("ROD")) {
                if (u.contains("ROD")) return new ItemStack(Items.FISHING_ROD);
                return new ItemStack(Items.BLAZE_ROD);
            }
            if (u.contains("DRILL") || u.contains("PICKAXE") || u.contains("GAUNTLET")) return new ItemStack(Items.DIAMOND_PICKAXE);
            if (u.contains("AXE") || u.contains("TREECAPITATOR") || u.contains("CHOPPER")) return new ItemStack(Items.GOLDEN_AXE);
            if (u.contains("HOE") || u.contains("DICER")) return new ItemStack(Items.DIAMOND_HOE);
            if (u.contains("ENCHANTMENT") || u.contains("BOOK") || u.contains("ULTIMATE")) return new ItemStack(Items.ENCHANTED_BOOK);
            if (u.contains("COMPACTOR") || u.contains("MINION") || u.contains("DROPPER")) return new ItemStack(Items.DROPPER);
            if (u.contains("LAVA") || u.contains("BUCKET")) return new ItemStack(Items.LAVA_BUCKET);
            if (u.contains("GEM") || u.contains("JASPER") || u.contains("RUBY") || u.contains("JADE") || u.contains("AMBER") || u.contains("TOPAZ") || u.contains("SAPPHIRE") || u.contains("AMETHYST") || u.contains("OPAL")) {
                return new ItemStack(Items.AMETHYST_SHARD);
            }
            if (u.contains("DIAMOND")) return new ItemStack(Items.DIAMOND);
            if (u.contains("EMERALD")) return new ItemStack(Items.EMERALD);
            if (u.contains("GOLD")) return new ItemStack(Items.GOLD_INGOT);
            if (u.contains("IRON")) return new ItemStack(Items.IRON_INGOT);
            if (u.contains("REDSTONE")) return new ItemStack(Items.REDSTONE);
            if (u.contains("LAPIS")) return new ItemStack(Items.LAPIS_LAZULI);
            if (u.contains("COAL")) return new ItemStack(Items.COAL);
            if (u.contains("QUARTZ")) return new ItemStack(Items.QUARTZ);
            if (u.contains("OBSIDIAN")) return new ItemStack(Items.OBSIDIAN);
            if (u.contains("ENDER") || u.contains("EYE") || u.contains("NULL")) return new ItemStack(Items.ENDER_EYE);
            if (u.contains("STRING") || u.contains("SILK")) return new ItemStack(Items.STRING);
            if (u.contains("MITHRIL")) return new ItemStack(Items.PRISMARINE_CRYSTALS);
            if (u.contains("TITANIUM")) return new ItemStack(Items.POLISHED_DIORITE);
            if (u.contains("FLESH") || u.contains("REVENANT")) return new ItemStack(Items.ROTTEN_FLESH);
            if (u.contains("BONE")) return new ItemStack(Items.BONE);
            if (u.contains("WHEAT") || u.contains("HAY")) return new ItemStack(Items.WHEAT);
            if (u.contains("CARROT")) return new ItemStack(Items.CARROT);
            if (u.contains("POTATO")) return new ItemStack(Items.POTATO);
            if (u.contains("WART")) return new ItemStack(Items.NETHER_WART);
            if (u.contains("SUGAR") || u.contains("CANE")) return new ItemStack(Items.SUGAR_CANE);
            if (u.contains("MELON")) return new ItemStack(Items.MELON_SLICE);
            if (u.contains("PUMPKIN")) return new ItemStack(Items.PUMPKIN);
            if (u.contains("MUSHROOM")) return new ItemStack(Items.RED_MUSHROOM);
            if (u.contains("CACTUS")) return new ItemStack(Items.CACTUS);
            if (u.contains("COCOA")) return new ItemStack(Items.COCOA_BEANS);
            if (u.contains("WOOD") || u.contains("LOG") || u.contains("OAK") || u.contains("BIRCH") || u.contains("SPRUCE")) return new ItemStack(Items.OAK_LOG);
            if (u.contains("TALISMAN") || u.contains("RING") || u.contains("ARTIFACT") || u.contains("RELIC")) return new ItemStack(Items.NETHER_STAR);
            return new ItemStack(Items.CHEST);
        }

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

            CompletableFuture<Map<String, BzProductData>> bazaarFuture = fetchBazaarProducts();
            CompletableFuture<List<RawAuction>> auctionsFuture = fetchAllBinAuctions();

            bazaarFuture.thenCombine(auctionsFuture, (bazaarMap, rawAuctions) -> {
                processFlips(bazaarMap, rawAuctions);
                return null;
            }).exceptionally(ex -> {
                isLoading = false;
                statusText = "API Error: " + ex.getMessage();
                return null;
            });
        }

        private static CompletableFuture<Map<String, BzProductData>> fetchBazaarProducts() {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(API_BASE + "bazaar"))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

            return HTTP_CLIENT.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenApply(res -> {
                    Map<String, BzProductData> map = new HashMap<>();
                    JsonObject root = JsonParser.parseString(res.body()).getAsJsonObject();
                    if (!root.has("products")) return map;
                    JsonObject products = root.getAsJsonObject("products");
                    for (String key : products.keySet()) {
                        JsonObject prod = products.getAsJsonObject(key);

                        double buyOrder = 0.0;
                        double sellOffer = 0.0;
                        long buyWeek = 0L;
                        long sellWeek = 0L;

                        JsonArray sellSummary = prod.getAsJsonArray("sell_summary");
                        if (sellSummary != null && !sellSummary.isEmpty()) {
                            buyOrder = sellSummary.get(0).getAsJsonObject().get("pricePerUnit").getAsDouble();
                        }
                        JsonArray buySummary = prod.getAsJsonArray("buy_summary");
                        if (buySummary != null && !buySummary.isEmpty()) {
                            sellOffer = buySummary.get(0).getAsJsonObject().get("pricePerUnit").getAsDouble();
                        }

                        if (prod.has("quick_status")) {
                            JsonObject qs = prod.getAsJsonObject("quick_status");
                            if (buyOrder <= 0 && qs.has("sellPrice")) buyOrder = qs.get("sellPrice").getAsDouble();
                            if (sellOffer <= 0 && qs.has("buyPrice")) sellOffer = qs.get("buyPrice").getAsDouble();
                            if (qs.has("buyMovingWeek")) buyWeek = qs.get("buyMovingWeek").getAsLong();
                            if (qs.has("sellMovingWeek")) sellWeek = qs.get("sellMovingWeek").getAsLong();
                        }

                        map.put(key, new BzProductData(key, buyOrder, sellOffer, buyWeek, sellWeek));
                    }
                    return map;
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
                    List<String> mods = detectModifiers(rawName, lore);
                    String modSignature = mods.isEmpty() ? "CLEAN" : String.join("+", mods);
                    String baseKey = normalizeItemKey(cleanName) + "|" + tier.toUpperCase(Locale.ROOT) + "|" + modSignature;
                    list.add(new RawAuction(uuid, cleanName, baseKey, tier, price, lore, mods, false, "", 0));
                }
            }
            return list;
        }

        private static void processFlips(Map<String, BzProductData> bazaarMap, List<RawAuction> allAuctions) {
            Map<String, List<RawAuction>> groupedItems = new HashMap<>();
            Map<String, List<RawAuction>> groupedPets = new HashMap<>();
            Map<String, Long> simpleLbinMap = new HashMap<>();

            for (RawAuction auc : allAuctions) {
                if (auc.isPet()) {
                    String petKey = auc.petSpecies().toUpperCase(Locale.ROOT) + "|" + auc.tier().toUpperCase(Locale.ROOT);
                    groupedPets.computeIfAbsent(petKey, k -> new ArrayList<>()).add(auc);
                } else {
                    groupedItems.computeIfAbsent(auc.baseKey(), k -> new ArrayList<>()).add(auc);
                    String simpleName = normalizeItemKey(auc.cleanName());
                    simpleLbinMap.merge(simpleName, auc.price(), Math::min);
                }
            }

            // 1. BIN Flips (grouped by name + rarity + modifier tier so clean vs upgraded never miscompare)
            List<BinFlip> foundBins = new ArrayList<>();
            for (Map.Entry<String, List<RawAuction>> entry : groupedItems.entrySet()) {
                List<RawAuction> listings = entry.getValue();
                listings.sort(Comparator.comparingLong(RawAuction::price));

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
                        lowest.modifiers(),
                        resolveIconStack(lowest.cleanName(), false, false)
                    ));
                }
            }
            foundBins.sort((a, b) -> Long.compare(b.netProfit, a.netProfit));

            // 2. Pet XP Flips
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
                            coinsPerXp,
                            resolveIconStack(cheapestLow.petSpecies(), true, false)
                        ));
                    }
                }
            }
            foundPets.sort((a, b) -> Double.compare(b.coinsPerXp, a.coinsPerXp));

            // 3. BZ -> AH Craft Flips
            List<CraftFlip> foundCrafts = new ArrayList<>();
            for (CraftRecipe recipe : CRAFT_RECIPES) {
                Long lbin = simpleLbinMap.get(recipe.ahKey());
                if (lbin == null) continue;

                double totalMatCost = 0.0;
                boolean missingMat = false;
                List<String> matParts = new ArrayList<>();

                for (Map.Entry<String, Integer> mat : recipe.materials().entrySet()) {
                    BzProductData bz = bazaarMap.get(mat.getKey());
                    if (bz == null || bz.buyOrderPrice() <= 0) {
                        missingMat = true;
                        break;
                    }
                    totalMatCost += bz.buyOrderPrice() * mat.getValue();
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
                        roi,
                        resolveIconStack(recipe.displayName(), false, false)
                    ));
                }
            }
            foundCrafts.sort((a, b) -> Long.compare(b.netProfit, a.netProfit));

            // 4. Bazaar Order Flips & 5. Attribute Shard Hunting
            List<BzFlip> foundBz = new ArrayList<>();
            List<ShardHunt> foundShards = new ArrayList<>();

            for (BzProductData bz : bazaarMap.values()) {
                double buy = bz.buyOrderPrice();
                double sell = bz.sellOfferPrice();
                long minWeekVol = Math.min(bz.buyMovingWeek(), bz.sellMovingWeek());

                if (buy >= 100.0 && sell > buy && buy <= maxBudget && minWeekVol >= 1_500L) {
                    double afterTaxSell = sell * 0.9875;
                    double margin = afterTaxSell - buy;
                    double roi = (margin * 100.0) / buy;

                    if (margin >= 25.0 && roi >= 2.0 && roi <= 350.0) {
                        double hourlyVolEstimate = Math.min(minWeekVol / 168.0, 2000.0);
                        double score = margin * Math.sqrt(hourlyVolEstimate);
                        String formattedName = formatProductId(bz.id());
                        foundBz.add(new BzFlip(
                            bz.id(),
                            formattedName,
                            buy,
                            sell,
                            margin,
                            roi,
                            minWeekVol,
                            score,
                            resolveIconStack(bz.id(), false, bz.id().startsWith("SHARD_"))
                        ));
                    }
                }

                if (bz.id().startsWith("SHARD_") && (buy > 0 || sell > 0)) {
                    String guide = SHARD_GUIDE_MAP.getOrDefault(bz.id(), "Galatea / Hunting Box | Huntax or Fusion");
                    String shardName = formatProductId(bz.id());
                    foundShards.add(new ShardHunt(
                        bz.id(),
                        shardName,
                        guide,
                        buy,
                        sell,
                        bz.buyMovingWeek(),
                        resolveIconStack(bz.id(), false, true)
                    ));
                }
            }
            foundBz.sort((a, b) -> Double.compare(b.score, a.score));
            foundShards.sort((a, b) -> {
                boolean aKnown = SHARD_GUIDE_MAP.containsKey(a.productId);
                boolean bKnown = SHARD_GUIDE_MAP.containsKey(b.productId);
                if (aKnown != bKnown) return Boolean.compare(bKnown, aKnown);
                return Double.compare(b.sellOfferPrice, a.sellOfferPrice);
            });

            binFlips = foundBins;
            petFlips = foundPets;
            craftFlips = foundCrafts;
            bzFlips = foundBz;
            shardHunts = foundShards;
            isLoading = false;
            statusText = String.format(
                "BIN: %d | BZ: %d | Shards: %d | Pet: %d | Crafts: %d",
                foundBins.size(), foundBz.size(), foundShards.size(), foundPets.size(), foundCrafts.size()
            );
        }

        private static String formatProductId(String id) {
            String raw = id.startsWith("SHARD_") ? id.substring(6) + "_SHARD" : id;
            String[] parts = raw.toLowerCase(Locale.ROOT).split("_");
            StringBuilder sb = new StringBuilder();
            for (String p : parts) {
                if (p.isEmpty()) continue;
                if (!sb.isEmpty()) sb.append(' ');
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            }
            return sb.toString();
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

        public static String formatDecimalCoins(double amount) {
            if (amount >= 1_000_000.0) return String.format(Locale.US, "%.2fM", amount / 1_000_000.0);
            if (amount >= 1_000.0) return String.format(Locale.US, "%.1fK", amount / 1_000.0);
            return String.format(Locale.US, "%.1f", amount);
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
            BIN_FLIPS("BIN Flips"),
            BZ_FLIPS("BZ Flips"),
            SHARDS("Shards"),
            PET_XP("Pet XP"),
            CRAFT_FLIPS("Crafts");

            final String label;
            Tab(String label) { this.label = label; }
        }

        private Tab activeTab = Tab.BIN_FLIPS;
        private int scrollOffset = 0;

        private static final int ROW_HEIGHT = 28;
        private static final int TOP_PANEL_Y = 66;
        private static final int TEXT_LEFT_OFFSET = 30;

        public BetterAHScreen() {
            super(Component.literal("BetterAH SkyBlock Flipper"));
        }

        @Override
        protected void init() {
            super.init();

            int panelWidth = Math.min(this.width - 20, 620);
            int left = (this.width - panelWidth) / 2;

            int tabWidth = 68;
            int gap = 3;
            Tab[] tabs = Tab.values();
            for (int i = 0; i < tabs.length; i++) {
                Tab tab = tabs[i];
                this.addRenderableWidget(Button.builder(Component.literal(tab.label), b -> switchTab(tab))
                    .bounds(left + i * (tabWidth + gap), 36, tabWidth, 20).build());
            }

            String derpyLabel = MarketScanner.derpyActive ? "Derpy: 4%" : "Derpy: 1%";
            this.addRenderableWidget(Button.builder(Component.literal(derpyLabel), b -> {
                MarketScanner.derpyActive = !MarketScanner.derpyActive;
                b.setMessage(Component.literal(MarketScanner.derpyActive ? "Derpy: 4%" : "Derpy: 1%"));
                MarketScanner.refreshMarketData();
            }).bounds(left + panelWidth - 122, 36, 66, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> MarketScanner.refreshMarketData())
                .bounds(left + panelWidth - 53, 36, 53, 20).build());
        }

        private void switchTab(Tab tab) {
            this.activeTab = tab;
            this.scrollOffset = 0;
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            super.extractRenderState(graphics, mouseX, mouseY, delta);

            int panelWidth = Math.min(this.width - 20, 620);
            int left = (this.width - panelWidth) / 2;
            int right = left + panelWidth;
            int bottom = this.height - 16;

            String budgetStr = MarketScanner.maxBudget == Long.MAX_VALUE
                ? "Unlimited"
                : MarketScanner.formatCoins(MarketScanner.maxBudget);

            graphics.text(this.font, Component.literal("§6§lBetterAH §7| §fPurse Cap: §e" + budgetStr + " §8[" + activeTab.label + "]"), left, 12, 0xFFFFFFFF, true);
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
                    graphics.item(flip.icon, left + 8, y + 5);

                    String modBadge = flip.modifiers.isEmpty() ? "" : " §b[" + String.join(", ", flip.modifiers) + "]";
                    graphics.text(this.font, Component.literal("§f" + flip.itemName + " §8(" + flip.tier + ")" + modBadge), left + TEXT_LEFT_OFFSET, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Buy: §e%s §7-> Sell: §e%s §7| Net Profit: §a+%s §7(§a%.1f%% ROI§7)",
                        MarketScanner.formatCoins(flip.buyPrice),
                        MarketScanner.formatCoins(flip.targetSellPrice),
                        MarketScanner.formatCoins(flip.netProfit),
                        flip.roiPercent
                    );
                    graphics.text(this.font, Component.literal(stats), left + TEXT_LEFT_OFFSET, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.BZ_FLIPS) {
                List<BzFlip> list = MarketScanner.bzFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    BzFlip bz = list.get(i);
                    boolean hovered = mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= y && mouseY <= y + ROW_HEIGHT - 2;
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, hovered ? 0xCC263244 : 0xAA191E28);
                    graphics.item(bz.icon, left + 8, y + 5);

                    graphics.text(this.font, Component.literal("§b" + bz.displayName + " §8(7d Vol: " + MarketScanner.formatCoins(bz.weeklyVolume) + ")"), left + TEXT_LEFT_OFFSET, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Order: §e%s §7-> Offer: §e%s §7| Net/ea: §a+%s §7(§a%.1f%% ROI§7)",
                        MarketScanner.formatDecimalCoins(bz.buyOrderPrice),
                        MarketScanner.formatDecimalCoins(bz.sellOfferPrice),
                        MarketScanner.formatDecimalCoins(bz.netMarginPerUnit),
                        bz.roiPercent
                    );
                    graphics.text(this.font, Component.literal(stats), left + TEXT_LEFT_OFFSET, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.SHARDS) {
                List<ShardHunt> list = MarketScanner.shardHunts;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    ShardHunt shard = list.get(i);
                    boolean hovered = mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= y && mouseY <= y + ROW_HEIGHT - 2;
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, hovered ? 0xCC263244 : 0xAA191E28);
                    graphics.item(shard.icon, left + 8, y + 5);

                    graphics.text(this.font, Component.literal("§a" + shard.shardName + " §8| §7" + shard.locationAndMethod), left + TEXT_LEFT_OFFSET, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Insta-Sell: §e%s §7| Sell Offer: §a%s §7| 7d Demand: §b%s",
                        MarketScanner.formatDecimalCoins(shard.instaSellPrice),
                        MarketScanner.formatDecimalCoins(shard.sellOfferPrice),
                        MarketScanner.formatCoins(shard.weeklySales)
                    );
                    graphics.text(this.font, Component.literal(stats), left + TEXT_LEFT_OFFSET, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.PET_XP) {
                List<PetFlip> list = MarketScanner.petFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    PetFlip pet = list.get(i);
                    boolean hovered = mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= y && mouseY <= y + ROW_HEIGHT - 2;
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, hovered ? 0xCC263244 : 0xAA191E28);
                    graphics.item(pet.icon, left + 8, y + 5);

                    graphics.text(this.font, Component.literal("§d[Lvl " + pet.currentLevel + " -> 100] §f" + pet.petName + " §8(" + pet.rarity + ")"), left + TEXT_LEFT_OFFSET, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7Low: §e%s §7-> L100: §e%s §7| Net: §a+%s §7| §b%.3f Coins/XP",
                        MarketScanner.formatCoins(pet.lowBuyPrice),
                        MarketScanner.formatCoins(pet.lvl100SellPrice),
                        MarketScanner.formatCoins(pet.netProfit),
                        pet.coinsPerXp
                    );
                    graphics.text(this.font, Component.literal(stats), left + TEXT_LEFT_OFFSET, y + 15, 0xFFCCCCCC, false);
                    y += ROW_HEIGHT;
                }
            } else if (activeTab == Tab.CRAFT_FLIPS) {
                List<CraftFlip> list = MarketScanner.craftFlips;
                renderEmptyHintIfNeeded(graphics, list.isEmpty(), left + 10, y + 6);

                for (int i = scrollOffset; i < Math.min(list.size(), scrollOffset + visibleRows); i++) {
                    CraftFlip craft = list.get(i);
                    graphics.fill(left + 4, y, right - 4, y + ROW_HEIGHT - 2, 0xAA191E28);
                    graphics.item(craft.icon, left + 8, y + 5);

                    graphics.text(this.font, Component.literal("§6" + craft.resultName + " §8(" + craft.recipeSummary + ")"), left + TEXT_LEFT_OFFSET, y + 4, 0xFFFFFFFF, false);

                    String stats = String.format(
                        "§7BZ Craft Cost: §e%s §7-> AH LBIN: §e%s §7| Net Profit: §a+%s §7(§a%.1f%% ROI§7)",
                        MarketScanner.formatCoins(craft.craftCost),
                        MarketScanner.formatCoins(craft.lowestBin),
                        MarketScanner.formatCoins(craft.netProfit),
                        craft.roiPercent
                    );
                    graphics.text(this.font, Component.literal(stats), left + TEXT_LEFT_OFFSET, y + 15, 0xFFCCCCCC, false);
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

            int panelWidth = Math.min(this.width - 20, 620);
            int left = (this.width - panelWidth) / 2;
            int right = left + panelWidth;
            int bottom = this.height - 16;

            if (mouseX >= left + 4 && mouseX <= right - 4 && mouseY >= TOP_PANEL_Y + 4 && mouseY <= bottom) {
                int clickedIndex = scrollOffset + (int) ((mouseY - (TOP_PANEL_Y + 4)) / ROW_HEIGHT);

                if (this.minecraft != null && this.minecraft.player != null) {
                    if (activeTab == Tab.BIN_FLIPS && clickedIndex < MarketScanner.binFlips.size()) {
                        this.minecraft.player.connection.sendCommand("viewauction " + MarketScanner.binFlips.get(clickedIndex).uuid);
                        this.onClose();
                        return true;
                    } else if (activeTab == Tab.PET_XP && clickedIndex < MarketScanner.petFlips.size()) {
                        this.minecraft.player.connection.sendCommand("viewauction " + MarketScanner.petFlips.get(clickedIndex).uuid);
                        this.onClose();
                        return true;
                    } else if (activeTab == Tab.BZ_FLIPS && clickedIndex < MarketScanner.bzFlips.size()) {
                        this.minecraft.player.connection.sendCommand("bz " + MarketScanner.bzFlips.get(clickedIndex).displayName);
                        this.onClose();
                        return true;
                    } else if (activeTab == Tab.SHARDS && clickedIndex < MarketScanner.shardHunts.size()) {
                        this.minecraft.player.connection.sendCommand("bz " + MarketScanner.shardHunts.get(clickedIndex).shardName);
                        this.onClose();
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            int maxItems = switch (activeTab) {
                case BIN_FLIPS -> MarketScanner.binFlips.size();
                case BZ_FLIPS -> MarketScanner.bzFlips.size();
                case SHARDS -> MarketScanner.shardHunts.size();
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

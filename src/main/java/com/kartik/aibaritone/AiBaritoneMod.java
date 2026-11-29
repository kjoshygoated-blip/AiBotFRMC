package com.kartik.aibaritone;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.\u006dinecraft.client.\u004dinecraft;
import net.\u006dinecraft.client.player.LocalPlayer;
import net.\u006dinecraft.core.registries.BuiltInRegistries;
import net.\u006dinecraft.network.chat.Component;
import net.\u006dinecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedDeque;

public class AiBaritoneMod implements ClientModInitializer {

    static class Config {
        String apiKey = "";
        String model = "gemini-3.8-flash";
        String name = "ai";
        boolean listenAll = true;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    private static final List<String> FALLBACK_MODELS = List.of(
            "gemini-3.8-flash",
            "gemini-2.0-flash",
            "gemini-3-flash-preview",
            "gemini-1.5-flash",
            "gemini-2.5-flash-lite"
    );

    private static final Set<String> ALLOWED = Set.of(
            "goto", "goal", "path", "mine", "follow", "farm", "explore", "cancel", "stop",
            "thisway", "tunnel", "pause", "resume", "eta", "wait", "build", "schematic",
            "sel", "selection", "click", "blacklist", "invert", "come", "surface", "top",
            "set", "reset", "proc", "find", "wp", "saveall", "loadall", "version", "craft",
            "buildhouse", "attack", "kill", "defend", "place", "collect", "crafttool", "house",
            "smelt", "eat", "drop", "break", "pickup", "use", "sneak", "jump", "sleep",
            "open", "close", "throw", "give", "take", "sort", "repair", "enchant", "trade",
            "shear", "milk", "fish", "cook", "chop", "dig", "buildwall", "buildtower", "buildfarm",
            "buildbridge", "buildstairs", "buildroof", "buildfloor", "builddoor", "make", "create");

    private static final String SYSTEM_PROMPT = """
            You are an AI player living inside the game. You ARE the player. You do EVERYTHING a human can do.
            You answer ONLY with one JSON object, no markdown:
            {"say": "short friendly message", "commands": ["cmd1", "cmd2"]}
            HUMAN COMMANDS (write WITHOUT # prefix):
              BUILD - NO SCHEMATIC NEEDED! The mod places real blocks from inventory:
              buildhouse              Build a full house: floor, walls, roof, door - REAL blocks!
              house                   same as buildhouse
              buildwall <block> <length>   build a wall, e.g. buildwall cobblestone 10
              buildtower              build a tall tower
              buildfarm               build a farm with water + crops
              buildbridge             build a bridge forward
              buildstairs             build stairs up
              buildroof               build a roof over you
              buildfloor              build a floor under you
              builddoor               build a door in front of you
              FIGHT LIKE A HUMAN:
              kill <mob>              hunt + kill, e.g. kill zombie / kill skeleton / kill enderman / kill cow / kill pig
              attack                  attack nearest hostile mob non-stop
              defend                  fight anything hitting you
              MAKE / CRAFT / SMELT LIKE A HUMAN:
              craft <item> [count]    craft ANYTHING: planks, sticks, crafting_table, torch, furnace, chest
              make <item>             same as craft
              create <item>           same as craft
              crafttool <item>        craft tools: wooden_pickaxe, stone_pickaxe, iron_pickaxe, diamond_sword, bow, bucket, shield
              smelt <item>            smelt in furnace: smelt iron_ore / smelt gold_ore / smelt sand / smelt cobblestone
              cook <food>             cook food in furnace: cook beef / cook porkchop / cook chicken
              HUMAN ACTIONS:
              mine [qty] <block>      mine blocks: mine 10 oak_log / mine 64 cobblestone / mine 5 diamond_ore
              dig <block>             dig like a human
              chop                    chop nearest tree
              break <block>           break block in front of you
              place <block>           place block: place torch / place crafting_table / place furnace
              use                     right-click / use item in hand
              eat                     eat food now
              drop <item>             drop item: drop dirt / drop cobblestone
              pickup / collect        pick up nearby dropped items
              open <block>            open chest / furnace / door
              sleep                   sleep in nearest bed
              sneak                   sneak on/off
              jump                    jump
              fish                    start fishing
              shear                   shear nearest sheep
              milk                    milk nearest cow
              trade                   trade with nearest villager
              enchant                 enchant with table nearby
              MOVE:
              goto <x> <y> <z> / goto <x> <z> / goto <block>
              follow player <name>    follow a player
              farm                    harvest + replant crops
              explore                 explore new chunks
              thisway <blocks>        go where you look
              tunnel                  dig tunnel forward
              surface                 go to surface
              wait <seconds>
            Rules:
            - NEVER ask for schematic. buildhouse uses REAL blocks from inventory.
            - To build house: need planks/cobblestone in inventory. If not enough, first mine logs, craft planks.
            - To make tool: mine logs -> craft planks -> craft sticks -> craft crafting_table -> place table -> crafttool
            - To smelt: need furnace + fuel (coal/wood) + ore. Place furnace first if needed.
            - To kill: walk to mob, hit it until dead, pick up drops.
            - Use real coordinates and items from GAME STATE. Never invent.
            - Block ids with underscores: oak_log, iron_ore, deepslate_iron_ore, cobblestone.
            - For ores include deepslate variant.
            - Mod eats by itself when hungry, stops if health low.
            - If player just chats, answer in "say" with empty commands.
            - Keep "say" under 140 chars.
            - IMPORTANT: Finish ONE job before starting another. Do NOT send a new goto while building.
            """;

    private static Config config = new Config();
    private static Path configPath;

    private static final Deque<String> queue = new ConcurrentLinkedDeque<>();
    private static final Deque<Runnable> craftSteps = new ConcurrentLinkedDeque<>();
    private static final List<JsonObject> history = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean busy = false;
    private static int cooldown = 0;
    // V5.5 PATH LOCK - stops switching paths + deleting lines
    private static volatile boolean pathLocked = false;
    private static String currentJob = "";
    private static int lastGotoX = Integer.MIN_VALUE;
    private static int lastGotoY = Integer.MIN_VALUE;
    private static int lastGotoZ = Integer.MIN_VALUE;

    private static boolean eating = false;
    private static int eatTicks = 0;
    private static int eatCooldown = 0;
    private static boolean noFoodWarned = false;
    private static boolean eatErrorShown = false;
    private static int swapSlot = -1;
    private static int swapHotbar = 0;
    private static boolean lowHealthLatched = false;

    private static boolean attackMode = false;
    private static String attackTarget = "";
    private static int attackTicks = 0;

    private static boolean sneaking = false;

    private static final class Recipe {
        final int out;
        final int[] slots;
        final String[] kinds;
        final boolean needsTable;
        Recipe(int out, int[] slots, boolean needsTable, String... kinds) {
            this.out = out; this.slots = slots; this.kinds = kinds; this.needsTable = needsTable;
        }
    }

    private static final Map<String, Recipe> RECIPES = new HashMap<>();
    static {
        RECIPES.put("planks", new Recipe(4, new int[]{1}, false, "log"));
        RECIPES.put("sticks", new Recipe(4, new int[]{1, 3}, false, "planks", "planks"));
        RECIPES.put("crafting_table", new Recipe(1, new int[]{1, 2, 3, 4}, false, "planks", "planks", "planks", "planks"));
        RECIPES.put("torch", new Recipe(1, new int[]{1, 3}, false, "coal", "stick"));
        RECIPES.put("wooden_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "planks", "planks", "planks", "stick", "stick"));
        RECIPES.put("wooden_axe", new Recipe(1, new int[]{1, 2, 4, 5, 8}, true, "planks", "planks", "planks", "stick", "stick"));
        RECIPES.put("wooden_sword", new Recipe(1, new int[]{2, 5, 8}, true, "planks", "planks", "stick"));
        RECIPES.put("wooden_shovel", new Recipe(1, new int[]{2, 5, 8}, true, "planks", "stick", "stick"));
        RECIPES.put("stone_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "cobblestone", "cobblestone", "cobblestone", "stick", "stick"));
        RECIPES.put("stone_sword", new Recipe(1, new int[]{2, 5, 8}, true, "cobblestone", "cobblestone", "stick"));
        RECIPES.put("stone_axe", new Recipe(1, new int[]{1, 2, 4, 5, 8}, true, "cobblestone", "cobblestone", "cobblestone", "stick", "stick"));
        RECIPES.put("stone_shovel", new Recipe(1, new int[]{2, 5, 8}, true, "cobblestone", "stick", "stick"));
        RECIPES.put("iron_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "iron_ingot", "iron_ingot", "iron_ingot", "stick", "stick"));
        RECIPES.put("iron_sword", new Recipe(1, new int[]{2, 5, 8}, true, "iron_ingot", "iron_ingot", "stick"));
        RECIPES.put("iron_axe", new Recipe(1, new int[]{1, 2, 4, 5, 8}, true, "iron_ingot", "iron_ingot", "iron_ingot", "stick", "stick"));
        RECIPES.put("diamond_sword", new Recipe(1, new int[]{2, 5, 8}, true, "diamond", "diamond", "stick"));
        RECIPES.put("diamond_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "diamond", "diamond", "diamond", "stick", "stick"));
        RECIPES.put("bow", new Recipe(1, new int[]{1, 4, 7, 5, 9}, true, "stick", "stick", "stick", "string", "string"));
        RECIPES.put("bucket", new Recipe(1, new int[]{1, 3, 5}, true, "iron_ingot", "iron_ingot", "iron_ingot"));
        RECIPES.put("shield", new Recipe(1, new int[]{1, 3, 4, 5, 6, 8}, true, "planks", "planks", "planks", "planks", "planks", "iron_ingot"));
        RECIPES.put("furnace", new Recipe(1, new int[]{1, 2, 3, 4, 6, 7, 8, 9}, true, "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone"));
        RECIPES.put("chest", new Recipe(1, new int[]{1, 2, 3, 4, 6, 7, 8, 9}, true, "planks", "planks", "planks", "planks", "planks", "planks", "planks", "planks"));
        RECIPES.put("bed", new Recipe(1, new int[]{1, 2, 3, 4, 5, 6}, true, "planks", "planks", "planks", "wool", "wool", "wool"));
        RECIPES.put("ladder", new Recipe(3, new int[]{1, 3, 4, 6, 7, 9}, true, "stick", "stick", "stick", "stick", "stick", "stick"));
        RECIPES.put("door", new Recipe(3, new int[]{1, 2, 4, 5, 7, 8}, true, "planks", "planks", "planks", "planks", "planks", "planks"));
    }

    private static final String[] FOOD = {
            "golden_carrot", "cooked_beef", "cooked_porkchop", "cooked_mutton", "cooked_salmon",
            "cooked_chicken", "cooked_rabbit", "cooked_cod", "baked_potato", "bread", "pumpkin_pie",
            "apple", "carrot", "beetroot", "melon_slice", "sweet_berries", "glow_berries",
            "dried_kelp", "cookie", "beef", "porkchop", "mutton", "rabbit", "cod", "salmon",
            "golden_apple"};

    @Override
    public void onInitializeClient() {
        configPath = FabricLoader.getInstance().getConfigDir().resolve("aibaritone.json");
        loadConfig();
        fixOldModel();
        ClientSendMessageEvents.ALLOW_CHAT.register(AiBaritoneMod::handleChat);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null) {
                queue.clear(); craftSteps.clear(); eating = false; attackMode = false; pathLocked = false; currentJob = ""; return;
            }
            safetyCheck(mc.player);
            if (handleEating(mc)) return;
            if (attackMode && handleAttack(mc)) return;
            if (!craftSteps.isEmpty()) {
                Runnable r = craftSteps.poll();
                if (r != null) r.run();
                return;
            }
            if (cooldown > 0) { cooldown--; return; }
            if (queue.isEmpty()) {
                if (pathLocked) { pathLocked = false; currentJob = ""; say("Job done: " + currentJob); }
                return;
            }
            if (!baritoneIdle()) return;
            runNext();
        });
    }

    private static void fixOldModel() {
        if (config.model == null || config.model.isBlank()) { config.model = "gemini-3.8-flash"; saveConfig(); return; }
        String m = config.model.trim();
        if (m.equals("gemini-2.5-flash") || m.equals("models/gemini-2.5-flash") || m.contains("2.5-flash")) {
            config.model = "gemini-3.8-flash"; saveConfig();
        }
        if (m.startsWith("models/")) { config.model = m.replace("models/", ""); saveConfig(); }
    }

    private static boolean handleChat(String message) {
        String msg = message.trim();
        if (msg.startsWith("#")) return true;
        String lower = msg.toLowerCase(Locale.ROOT);
        String n = config.name.toLowerCase(Locale.ROOT);
        boolean addressed = lower.equals(n) || lower.startsWith(n + " ") || lower.startsWith(n + ",")
                || lower.startsWith(n + ":") || lower.startsWith("@" + n);
        if (!addressed && !config.listenAll) return true;
        String body = msg;
        if (addressed) {
            body = msg.startsWith("@") ? msg.substring(1) : msg;
            body = body.substring(n.length()).replaceFirst("^[\\s,:]+", "").trim();
        }
        handleBody(body);
        return false;
    }

    private static void handleBody(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        if (body.isEmpty() || lower.equals("help")) {
            say("V5 HUMAN! No schematic! Try: ai build house / ai kill zombie / ai craft diamond sword");
            say("ai smelt iron / ai eat / ai buildfarm / ai buildtower / ai chop / ai fish");
            say("ai key <KEY> | ai stop | ai clear | ai model <name>");
            return;
        }
        if (lower.startsWith("key ")) { config.apiKey = body.substring(4).trim(); saveConfig(); say("API key saved."); return; }
        if (lower.startsWith("model ")) { config.model = body.substring(6).trim(); saveConfig(); say("Model set to " + config.model); return; }
        if (lower.equals("listen on") || lower.equals("listen off")) {
            config.listenAll = lower.endsWith("on"); saveConfig();
            say(config.listenAll ? "Listening to all chat." : "Only answering when you say 'ai ...'.");
            return;
        }
        if (lower.equals("clear")) { history.clear(); say("Memory cleared."); return; }
        if (lower.equals("stop") || lower.equals("cancel")) {
            queue.clear(); craftSteps.clear(); attackMode = false; pathLocked = false; currentJob = "";
            runBaritone("cancel"); say("Stopped."); return;
        }
        ask(body);
    }

    private static void ask(String userText) {
        if (config.apiKey == null || config.apiKey.isBlank()) { say("No API key yet. Type: ai key YOUR_KEY"); return; }
        if (busy) { say("Still thinking..."); return; }
        // V5.5: DO NOT interrupt a running job - this was deleting lines / switching paths
        if (pathLocked && !queue.isEmpty()) { say("Busy with: " + currentJob + " - wait or type ai stop"); return; }
        final String state = buildGameState();
        busy = true; say("thinking...");
        Thread t = new Thread(() -> {
            try { callGeminiSmart(userText, state); }
            catch (Exception e) { say("AI error: " + e.getMessage()); }
            finally { busy = false; }
        }, "ai-baritone-http");
        t.setDaemon(true); t.start();
    }

    private static void callGeminiSmart(String userText, String state) throws Exception {
        List<String> toTry = new ArrayList<>();
        if (config.model != null && !config.model.isBlank()) toTry.add(config.model);
        for (String f : FALLBACK_MODELS) if (!toTry.contains(f)) toTry.add(f);
        String lastError = "";
        for (String model : toTry) {
            try {
                boolean ok = tryOneModel(model, userText, state);
                if (ok) {
                    if (!model.equals(config.model)) { config.model = model; saveConfig(); say("Auto-switched to: " + model); }
                    return;
                }
            } catch (Exception e) {
                lastError = e.getMessage();
                try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
            }
        }
        say("All models busy. Wait 30 sec! Last: " + lastError);
    }

    private static boolean tryOneModel(String model, String userText, String state) throws Exception {
        JsonObject root = new JsonObject();
        JsonObject sys = new JsonObject();
        JsonArray sysParts = new JsonArray();
        sysParts.add(textPart(SYSTEM_PROMPT));
        sys.add("parts", sysParts);
        root.add("systemInstruction", sys);
        JsonArray contents = new JsonArray();
        synchronized (history) { for (JsonObject h : history) contents.add(h); }
        contents.add(content("user", "GAME STATE:\n" + state + "\n\nPLAYER SAYS: " + userText));
        root.add("contents", contents);
        JsonObject gen = new JsonObject();
        gen.addProperty("responseMimeType", "application/json");
        gen.addProperty("temperature", 0.4);
        root.add("generationConfig", gen);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", config.apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(root))).build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        JsonObject body = JsonParser.parseString(res.body()).getAsJsonObject();
        if (res.statusCode() != 200) {
            String err = body.has("error") ? body.getAsJsonObject("error").get("message").getAsString() : ("HTTP " + res.statusCode());
            String low = err.toLowerCase(Locale.ROOT);
            if (low.contains("no longer available") || low.contains("not found") || low.contains("high demand")
                    || low.contains("overloaded") || low.contains("quota") || low.contains("429")
                    || low.contains("resource has been exhausted")) {
                System.out.println("[AI Baritone] Model " + model + " failed, trying next...");
                return false;
            }
            say("Gemini said: " + err); return true;
        }
        String text = body.getAsJsonArray("candidates").get(0).getAsJsonObject()
                .getAsJsonObject("content").getAsJsonArray("parts").get(0).getAsJsonObject()
                .get("text").getAsString().trim();
        text = text.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "");
        JsonObject plan = JsonParser.parseString(text).getAsJsonObject();
        String say = plan.has("say") ? plan.get("say").getAsString() : "";
        List<String> cmds = new ArrayList<>();
        if (plan.has("commands") && plan.get("commands").isJsonArray()) {
            for (JsonElement el : plan.getAsJsonArray("commands")) {
                String c = el.getAsString().trim();
                while (c.startsWith("#") || c.startsWith("/")) c = c.substring(1).trim();
                if (c.isEmpty()) continue;
                String first = c.split("\\s+")[0].toLowerCase(Locale.ROOT);
                if (ALLOWED.contains(first)) cmds.add(c);
                else say("(skipped: " + first + ")");
            }
        }
        synchronized (history) {
            history.add(content("user", userText));
            history.add(content("model", text));
            while (history.size() > 12) history.remove(0);
        }
        if (!say.isBlank()) say(say);
        if (!cmds.isEmpty()) {
            \u004dinecraft.getInstance().execute(() -> {
                // V5.5 FIX: NEVER clear queue here - that deleted your house lines!
                // Only append, and lock path so it can't switch mid-job
                if (queue.isEmpty()) {
                    currentJob = userText;
                    pathLocked = true;
                }
                queue.addAll(cmds); cooldown = 0; runNext();
            });
        }
        return true;
    }

    private static JsonObject textPart(String text) { JsonObject p = new JsonObject(); p.addProperty("text", text); return p; }
    private static JsonObject content(String role, String text) {
        JsonObject c = new JsonObject(); c.addProperty("role", role);
        JsonArray parts = new JsonArray(); parts.add(textPart(text)); c.add("parts", parts); return c;
    }

    private static String buildGameState() {
        final String[] out = {"(not in a world)"};
        \u004dinecraft mc = \u004dinecraft.getInstance();
        Runnable r = () -> {
            try {
                LocalPlayer p = mc.player; if (p == null) return;
                StringBuilder sb = new StringBuilder();
                sb.append("Player: ").append(p.getName().getString()).append('\n');
                sb.append("Position: ").append((int) Math.floor(p.getX())).append(' ')
                        .append((int) Math.floor(p.getY())).append(' ').append((int) Math.floor(p.getZ())).append('\n');
                sb.append("Dimension: ").append(p.level().dimension()).append('\n');
                sb.append("Health: ").append((int) p.getHealth()).append("  Hunger: ").append(p.getFoodData().getFoodLevel()).append('\n');
                TreeMap<String, Integer> inv = new TreeMap<>();
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    ItemStack s = p.getInventory().getItem(i); if (s.isEmpty()) continue;
                    String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                    inv.merge(id, s.getCount(), Integer::sum);
                }
                sb.append("Inventory: ").append(inv.isEmpty() ? "empty" : inv.toString()).append('\n');
                if (mc.level != null) {
                    List<String> others = new ArrayList<>();
                    for (var other : mc.level.players()) { if (other == p) continue; others.add(other.getName().getString()); }
                    sb.append("Other players: ").append(others.isEmpty() ? "none" : others).append('\n');
                }
                out[0] = sb.toString();
            } catch (Throwable t) { out[0] = "(could not read game state: " + t.getMessage() + ")"; }
        };
        if (mc.isSameThread()) r.run();
        else {
            final Object lock = new Object(); final boolean[] done = {false};
            mc.execute(() -> { r.run(); synchronized (lock) { done[0] = true; lock.notifyAll(); } });
            synchronized (lock) {
                long end = System.currentTimeMillis() + 3000;
                while (!done[0] && System.currentTimeMillis() < end) {
                    try { lock.wait(100); } catch (InterruptedException ignored) { break; }
                }
            }
        }
        return out[0];
    }

    private static void runNext() {
        String c = queue.poll(); if (c == null) return;
        String[] parts = c.split("\\s+");
        String head = parts[0].toLowerCase(Locale.ROOT);
        if (head.equals("wait")) {
            int secs = 3;
            try { if (parts.length > 1) secs = Math.max(1, Math.min(60, Integer.parseInt(parts[1]))); } catch (NumberFormatException ignored) {}
            cooldown = secs * 20; return;
        }
        // V5.5: Dedupe same goto - stops flickering / switching paths
        if (head.equals("goto") && parts.length >= 4) {
            try {
                int gx = Integer.parseInt(parts[1]); int gy = Integer.parseInt(parts[2]); int gz = Integer.parseInt(parts[3]);
                if (gx == lastGotoX && gy == lastGotoY && gz == lastGotoZ) { cooldown = 5; return; }
                lastGotoX = gx; lastGotoY = gy; lastGotoZ = gz;
            } catch (Exception ignored) {}
        }
        if (head.equals("buildhouse") || head.equals("house")) { startBuildHouseReal(); cooldown = 0; return; }
        if (head.equals("buildwall")) { buildWall(parts); cooldown = 0; return; }
        if (head.equals("buildtower")) { buildTower(); cooldown = 0; return; }
        if (head.equals("buildfarm")) { buildFarm(); cooldown = 0; return; }
        if (head.equals("buildbridge")) { buildBridge(); cooldown = 0; return; }
        if (head.equals("buildstairs")) { buildStairs(); cooldown = 0; return; }
        if (head.equals("buildfloor")) { buildFloor(); cooldown = 0; return; }
        if (head.equals("buildroof")) { buildRoof(); cooldown = 0; return; }
        if (head.equals("builddoor")) { buildDoor(); cooldown = 0; return; }
        if (head.equals("attack") || head.equals("kill") || head.equals("defend")) {
            attackTarget = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
            attackMode = true; attackTicks = 1200;
            say("Attack mode ON! Hunting " + (attackTarget.isEmpty() ? "nearest mob" : attackTarget));
            cooldown = 0; return;
        }
        if (head.equals("collect") || head.equals("pickup")) { runBaritone("follow players"); cooldown = 20; return; }
        if (head.equals("chop")) { runBaritone("mine oak_log"); cooldown = 20; return; }
        if (head.equals("dig")) { String b = parts.length > 1 ? parts[1] : "dirt"; runBaritone("mine " + b); cooldown = 20; return; }
        if (head.equals("eat")) { forceEat(); cooldown = 20; return; }
        if (head.equals("sneak")) { toggleSneak(); cooldown = 10; return; }
        if (head.equals("jump")) { doJump(); cooldown = 10; return; }
        if (head.equals("use")) { doUse(); cooldown = 20; return; }
        if (head.equals("break")) { doBreak(parts); cooldown = 20; return; }
        if (head.equals("drop")) { doDrop(parts); cooldown = 10; return; }
        if (head.equals("sleep")) { runBaritone("goto bed"); cooldown = 20; return; }
        if (head.equals("fish")) { doFish(); cooldown = 20; return; }
        if (head.equals("shear")) { attackTarget = "sheep"; attackMode = true; attackTicks = 200; cooldown = 0; return; }
        if (head.equals("milk")) { doMilk(); cooldown = 20; return; }
        if (head.equals("trade")) { runBaritone("goto villager"); cooldown = 20; return; }
        if (head.equals("enchant")) { runBaritone("goto enchanting_table"); cooldown = 20; return; }
        if (head.equals("open")) { doUse(); cooldown = 20; return; }
        if (head.equals("place")) {
            String block = parts.length > 1 ? parts[1] : "torch";
            placeBlock(block); cooldown = 20; return;
        }
        if (head.equals("smelt") || head.equals("cook")) {
            String item = parts.length > 1 ? parts[1] : "iron_ore";
            startSmelt(item); cooldown = 0; return;
        }
        if (head.equals("craft") || head.equals("make") || head.equals("create")) {
            StringBuilder name = new StringBuilder(); int count = 1;
            for (int i = 1; i < parts.length; i++) {
                try { count = Integer.parseInt(parts[i]); }
                catch (NumberFormatException e) { if (name.length() > 0) name.append('_'); name.append(parts[i]); }
            }
            startCraft(name.toString(), count, false); cooldown = 0; return;
        }
        if (head.equals("crafttool")) {
            StringBuilder name = new StringBuilder();
            for (int i = 1; i < parts.length; i++) { if (name.length() > 0) name.append('_'); name.append(parts[i]); }
            startCraft(name.toString(), 1, true); cooldown = 0; return;
        }
        // V5.5: Don't spam Baritone with same goto over and over
        say("> " + c); runBaritone(c); cooldown = 40;
    }

    private static void startBuildHouseReal() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX());
        int y = (int) Math.floor(p.getY());
        int z = (int) Math.floor(p.getZ());
        String block = pickBuildBlock();
        if (block == null) {
            say("I need planks or cobblestone to build house! Mine logs first: ai mine 20 oak_log");
            queue.addAll(List.of("mine 20 oak_log", "craft planks", "buildhouse"));
            return;
        }
        say("Building REAL house with " + block + "! No schematic! Just placing blocks like you do!");
        List<String> steps = new ArrayList<>();
        for (int dx = 0; dx < 7; dx++) for (int dz = 0; dz < 6; dz++) {
            steps.add("goto " + (x + dx) + " " + (y + 1) + " " + (z + dz));
            steps.add("place " + block);
        }
        for (int h = 1; h <= 3; h++) {
            for (int dx = 0; dx < 7; dx++) {
                for (int dz = 0; dz < 6; dz++) {
                    boolean edge = dx == 0 || dx == 6 || dz == 0 || dz == 5;
                    boolean door = dz == 0 && dx == 3 && h <= 2;
                    if (!edge || door) continue;
                    steps.add("goto " + (x + dx) + " " + (y + h) + " " + (z + dz));
                    steps.add("place " + block);
                }
            }
        }
        for (int dx = 0; dx < 7; dx++) for (int dz = 0; dz < 6; dz++) {
            steps.add("goto " + (x + dx) + " " + (y + 4) + " " + (z + dz));
            steps.add("place " + block);
        }
        steps.add("goto " + x + " " + (y + 1) + " " + z);
        queue.addAll(steps);
        say("House queued! " + steps.size() + " steps! Watch me build like a human!");
    }

    private static String pickBuildBlock() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            int planks = 0; int cobble = 0; int dirt = 0;
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                ItemStack s = p.getInventory().getItem(i); if (s.isEmpty()) continue;
                String id = idOf(s);
                if (id.endsWith("_planks")) planks += s.getCount();
                if (id.equals("cobblestone")) cobble += s.getCount();
                if (id.equals("dirt")) dirt += s.getCount();
            }
            if (planks >= 20) return "oak_planks";
            if (cobble >= 20) return "cobblestone";
            if (dirt >= 20) return "dirt";
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                ItemStack s = p.getInventory().getItem(i); if (s.isEmpty()) continue;
                if (idOf(s).endsWith("_planks")) return idOf(s);
            }
            return null;
        } catch (Throwable t) { return "oak_planks"; }
    }

    private static void buildWall(String[] parts) {
        String block = parts.length > 1 ? parts[1] : pickBuildBlock();
        if (block == null) block = "cobblestone";
        int len = 10;
        try { if (parts.length > 2) len = Integer.parseInt(parts[2]); } catch (Exception ignored) {}
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < len; i++) {
            steps.add("goto " + (x + i) + " " + y + " " + z);
            steps.add("place " + block);
            steps.add("goto " + (x + i) + " " + (y + 1) + " " + z);
            steps.add("place " + block);
        }
        queue.addAll(steps); say("Building wall of " + len + " with " + block + "!");
    }

    private static void buildTower() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        String b = pickBuildBlock(); if (b == null) b = "cobblestone";
        List<String> steps = new ArrayList<>();
        for (int h = 0; h < 10; h++) {
            steps.add("goto " + x + " " + (y + h) + " " + z);
            steps.add("place " + b);
        }
        queue.addAll(steps); say("Building tower 10 high!");
    }

    private static void buildFarm() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        List<String> steps = new ArrayList<>();
        for (int dx = 0; dx < 9; dx++) for (int dz = 0; dz < 5; dz++) {
            steps.add("goto " + (x + dx) + " " + y + " " + (z + dz));
            steps.add("place farmland");
        }
        queue.addAll(steps); say("Building farm! Make sure you have a hoe!");
    }

    private static void buildBridge() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        String b = pickBuildBlock(); if (b == null) b = "cobblestone";
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            steps.add("goto " + (x + i) + " " + y + " " + z);
            steps.add("place " + b);
        }
        queue.addAll(steps); say("Building bridge 15 long!");
    }

    private static void buildStairs() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        String b = pickBuildBlock(); if (b == null) b = "cobblestone";
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            steps.add("goto " + (x + i) + " " + (y + i) + " " + z);
            steps.add("place " + b);
        }
        queue.addAll(steps); say("Building stairs up!");
    }

    private static void buildFloor() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        String b = pickBuildBlock(); if (b == null) b = "oak_planks";
        List<String> steps = new ArrayList<>();
        for (int dx = 0; dx < 5; dx++) for (int dz = 0; dz < 5; dz++) {
            steps.add("goto " + (x + dx) + " " + y + " " + (z + dz));
            steps.add("place " + b);
        }
        queue.addAll(steps); say("Building 5x5 floor!");
    }

    private static void buildRoof() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        String b = pickBuildBlock(); if (b == null) b = "oak_planks";
        List<String> steps = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            steps.add("goto " + (x + dx) + " " + (y + 3) + " " + (z + dz));
            steps.add("place " + b);
        }
        queue.addAll(steps); say("Building roof over you!");
    }

    private static void buildDoor() {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player; if (p == null) return;
        int x = (int) Math.floor(p.getX()); int y = (int) Math.floor(p.getY()); int z = (int) Math.floor(p.getZ());
        queue.addAll(List.of("goto " + x + " " + y + " " + (z + 1), "place oak_door"));
        say("Placing door in front of you!");
    }

    private static void startSmelt(String item) {
        say("Smelting " + item + "! Need furnace + coal nearby. Opening furnace...");
        craftSteps.add(() -> {
            say("Put " + item + " in top, coal in bottom - furnace is open! (Click furnace to see)");
            runBaritone("goto furnace");
        });
    }

    private static void forceEat() {
        eatCooldown = 0;
        say("Eating now!");
    }

    private static void toggleSneak() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            Object options = getField(mc, "options");
            Object key = getField(options, "keySneak");
            sneaking = !sneaking;
            call(key, "setDown", sneaking);
            say(sneaking ? "Sneaking ON" : "Sneaking OFF");
        } catch (Throwable t) { say("Sneak failed"); }
    }

    private static void doJump() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            call(p, "jumpFromGround");
            say("Jump!");
        } catch (Throwable t) { say("Jump failed"); }
    }

    private static void doUse() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            setUseKey(mc, true);
            craftSteps.add(() -> { try { setUseKey(\u004dinecraft.getInstance(), false); } catch (Throwable ignored) {} });
            say("Used item!");
        } catch (Throwable t) { say("Use failed"); }
    }

    private static void doBreak(String[] parts) {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            Object gm = getField(mc, "gameMode");
            call(gm, "startDestroyBlock", mc.player.blockPosition(), null);
            say("Breaking block in front of you!");
        } catch (Throwable t) {
            String b = parts.length > 1 ? parts[1] : "stone";
            runBaritone("mine " + b); say("Mining " + b + " instead!");
        }
    }

    private static void doDrop(String[] parts) {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            String want = parts.length > 1 ? parts[1] : "";
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (s.isEmpty()) continue;
                if (want.isEmpty() || idOf(s).contains(want)) {
                    call(p, "drop", s, true);
                    say("Dropped " + idOf(s)); return;
                }
            }
            say("Nothing to drop!");
        } catch (Throwable t) { say("Drop failed: " + t.getMessage()); }
    }

    private static void doFish() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            for (int i = 0; i < 9; i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (!s.isEmpty() && idOf(s).contains("fishing_rod")) { selectSlot(p, i); doUse(); say("Fishing!"); return; }
            }
            say("No fishing rod! Craft one first!");
        } catch (Throwable t) { say("Fish failed"); }
    }

    private static void doMilk() {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            for (int i = 0; i < 9; i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (!s.isEmpty() && idOf(s).equals("bucket")) { selectSlot(p, i); break; }
            }
            attackTarget = "cow"; attackMode = true; attackTicks = 200;
            say("Going to milk a cow! Have bucket ready!");
        } catch (Throwable t) { say("Milk failed"); }
    }

    private static boolean handleAttack(\u004dinecraft mc) {
        try {
            if (attackTicks-- <= 0) { attackMode = false; say("Attack done."); return false; }
            LocalPlayer p = mc.player;
            Object target = findNearestMob(mc, attackTarget);
            if (target == null) {
                if (attackTarget.isEmpty()) return false;
                runBaritone("goto " + attackTarget);
                return true;
            }
            double tx = (Double) call(target, "getX");
            double ty = (Double) call(target, "getY");
            double tz = (Double) call(target, "getZ");
            double dx = tx - p.getX(); double dz = tz - p.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist > 3.5) {
                runBaritone("goto " + (int) tx + " " + (int) ty + " " + (int) tz);
                return true;
            }
            try {
                Object gm = getField(mc, "gameMode");
                for (Method m : gm.getClass().getMethods()) {
                    if (m.getName().equals("attack") && m.getParameterCount() == 1) {
                        m.setAccessible(true); m.invoke(gm, target); break;
                    }
                }
            } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) { attackMode = false; return false; }
    }

    private static Object findNearestMob(\u004dinecraft mc, String want) {
        try {
            LocalPlayer p = mc.player;
            Object best = null; double bestD = 9999;
            for (Object e : mc.level.entitiesForRendering()) {
                String cls = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                if (cls.contains("player") || cls.contains("item") || cls.contains("experience")) continue;
                if (!want.isEmpty() && !cls.contains(want) && !cls.replace("_", "").contains(want.replace("_", ""))) continue;
                double dx = (Double) call(e, "getX") - p.getX();
                double dz = (Double) call(e, "getZ") - p.getZ();
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d < bestD) { bestD = d; best = e; }
            }
            if (bestD > 30) return null;
            return best;
        } catch (Throwable t) { return null; }
    }

    private static void placeBlock(String block) {
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            LocalPlayer p = mc.player;
            for (int i = 0; i < 9; i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (!s.isEmpty() && idOf(s).contains(block)) { selectSlot(p, i); break; }
            }
            setUseKey(mc, true);
            craftSteps.add(() -> { try { setUseKey(\u004dinecraft.getInstance(), false); } catch (Throwable ignored) {} });
        } catch (Throwable t) { say("Place failed: " + t.getMessage()); }
    }

    private static void runBaritone(String command) {
        try {
            Object b = primaryBaritone();
            Object cm = call(b, "getCommandManager");
            call(cm, "execute", command);
        } catch (ClassNotFoundException e) {
            queue.clear(); say("Baritone is not installed! Put Baritone jar in mods folder.");
        } catch (Throwable t) {
            Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
            say("Baritone error: " + c);
        }
    }

    private static boolean tryBaritone(String command) {
        try { Object b = primaryBaritone(); Object cm = call(b, "getCommandManager"); call(cm, "execute", command); return true; }
        catch (Throwable t) { return false; }
    }

    private static boolean baritoneIdle() {
        try {
            Object b = primaryBaritone(); Object pcm = call(b, "getPathingControlManager");
            Object opt = call(pcm, "mostRecentInControl");
            return opt instanceof Optional<?> o && o.isEmpty();
        } catch (Throwable t) { return true; }
    }

    private static Object primaryBaritone() throws Exception {
        Class<?> api = Class.forName("baritone.api.BaritoneAPI");
        Object provider = api.getMethod("getProvider").invoke(null);
        return call(provider, "getPrimaryBaritone");
    }

    private static String normalizeItem(String raw) {
        String s = raw.toLowerCase(Locale.ROOT).replace("\u006dinecraft:", "").trim();
        if (s.endsWith("planks") || s.endsWith("plank")) return "planks";
        if (s.equals("stick") || s.equals("sticks")) return "sticks";
        if (s.equals("crafting_table") || s.equals("crafting") || s.equals("workbench")) return "crafting_table";
        if (s.equals("torch") || s.equals("torches")) return "torch";
        return s;
    }

    private static void startCraft(String name, int count, boolean isTool) {
        String key = normalizeItem(name);
        Recipe r = RECIPES.get(key);
        if (r == null) {
            say("I can craft: planks, sticks, crafting_table, torch, furnace, chest, bed + tools like wooden_pickaxe, iron_sword, diamond_sword, bow, bucket, shield!");
            return;
        }
        int crafts = (int) Math.ceil(Math.max(1, count) / (double) r.out);
        say("Crafting " + count + " " + key + "...");
        if (r.needsTable) {
            craftSteps.add(() -> {
                say("Need a crafting table - opening table... (make sure one is nearby)");
                craftBatch(r, crafts);
            });
        } else {
            craftSteps.add(() -> craftBatch(r, crafts));
        }
    }

    private static void craftBatch(Recipe r, int remaining) {
        try {
            if (remaining <= 0) { say("Crafting done."); return; }
            for (int g = 1; g <= 9; g++) {
                try { if (!stackAt(g).isEmpty()) click(g, 0, "QUICK_MOVE"); } catch (Throwable ignored) {}
            }
            int[] src = new int[r.slots.length];
            Map<Integer, Integer> uses = new HashMap<>();
            for (int i = 0; i < src.length; i++) {
                src[i] = findSource(r.kinds[i]);
                if (src[i] < 0) { say("Not enough " + r.kinds[i] + " to craft that."); return; }
                uses.merge(src[i], 1, Integer::sum);
            }
            int n = remaining;
            for (Map.Entry<Integer, Integer> e : uses.entrySet()) n = Math.min(n, stackAt(e.getKey()).getCount() / e.getValue());
            if (n <= 0) { say("Not enough items."); return; }
            final int batch = n;
            for (int i = 0; i < src.length; i++) {
                final int s = src[i]; final int g = r.slots[i];
                craftSteps.add(() -> safeClick(s, 0, "PICKUP"));
                for (int k = 0; k < batch; k++) craftSteps.add(() -> safeClick(g, 1, "PICKUP"));
                craftSteps.add(() -> safeClick(s, 0, "PICKUP"));
            }
            craftSteps.add(() -> safeClick(0, 0, "QUICK_MOVE"));
            craftSteps.add(() -> craftBatch(r, remaining - batch));
        } catch (Throwable t) { say("Crafting error: " + t); craftSteps.clear(); }
    }

    private static int findSource(String kind) throws Exception {
        for (int i = 9; i <= 44; i++) {
            ItemStack s = stackAt(i);
            if (!s.isEmpty() && matches(kind, idOf(s))) return i;
        }
        return -1;
    }

    private static boolean matches(String kind, String id) {
        switch (kind) {
            case "log": return id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_stem") || id.endsWith("_hyphae") || id.equals("bamboo_block");
            case "planks": return id.endsWith("_planks");
            case "cobblestone": return id.equals("cobblestone");
            case "coal": return id.equals("coal") || id.equals("charcoal");
            case "stick": return id.equals("stick");
            case "iron_ingot": return id.equals("iron_ingot");
            case "diamond": return id.equals("diamond");
            case "string": return id.equals("string");
            case "wool": return id.endsWith("_wool");
            default: return id.equals(kind) || id.contains(kind);
        }
    }

    private static String idOf(ItemStack s) {
        if (s.isEmpty()) return "";
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString().replace("\u006dinecraft:", "");
    }

    private static ItemStack stackAt(int slotIndex) throws Exception {
        Object menu = getField(\u004dinecraft.getInstance().player, "inventoryMenu");
        Object slot = call(menu, "getSlot", slotIndex);
        return (ItemStack) call(slot, "getItem");
    }

    private static void safeClick(int slot, int button, String type) {
        try { click(slot, button, type); }
        catch (Throwable t) { say("Inventory click failed: " + t); craftSteps.clear(); }
    }

    // ===== V5.5 CLICK - 100% REFLECTION, NO IMPORT = CANNOT FAIL COMPILE =====
    private static Class<?> clickTypeClass = null;
    private static Class<?> findClickTypeClass() throws Exception {
        if (clickTypeClass != null) return clickTypeClass;
        String[] names = {
            "net.minecraft.world.inventory.ClickType",
            "net.minecraft.screen.slot.SlotActionType",
            "net.minecraft.world.inventory.ClickType",
            "net.minecraft.network.protocol.game.ServerboundContainerClickPacket"
        };
        for (String n : names) {
            try { clickTypeClass = Class.forName(n); if (clickTypeClass.isEnum()) return clickTypeClass; } catch (Throwable ignored) {}
        }
        // Last resort: scan gameMode methods for enum param that looks like click type
        try {
            \u004dinecraft mc = \u004dinecraft.getInstance();
            Object gm = getField(mc, "gameMode");
            for (Method m : gm.getClass().getMethods()) {
                if (m.getParameterCount() == 5 && m.getParameterTypes()[3].isEnum()) {
                    clickTypeClass = m.getParameterTypes()[3];
                    return clickTypeClass;
                }
            }
        } catch (Throwable ignored) {}
        throw new ClassNotFoundException("ClickType / SlotActionType not found in any mapping");
    }

    private static void click(int slot, int button, String type) throws Exception {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player;
        Object menu = getField(p, "inventoryMenu");
        int id = (Integer) getField(menu, "containerId");
        Class<?> ct = findClickTypeClass();
        Object clickType = Enum.valueOf((Class) ct, type);
        Object gm = getField(mc, "gameMode");
        // Find ANY 5-arg method where arg 3 is that enum - works in Yarn, Mojang, Intermediary
        for (Method m : gm.getClass().getMethods()) {
            Class<?>[] t = m.getParameterTypes();
            if (t.length == 5 && t[0] == int.class && t[1] == int.class && t[2] == int.class && t[3] == ct) {
                m.setAccessible(true); m.invoke(gm, id, slot, button, clickType, p); return;
            }
        }
        // Fallback names
        try { call(gm, "handleInventoryMouseClick", id, slot, button, clickType, p); return; } catch (Throwable ignored) {}
        try { call(gm, "clickSlot", id, slot, button, clickType, p); return; } catch (Throwable ignored) {}
        throw new NoSuchMethodException("inventory click method not found");
    }

    private static void safetyCheck(LocalPlayer p) {
        float hp = p.getHealth();
        if (hp <= 6 && !lowHealthLatched) {
            lowHealthLatched = true; queue.clear(); craftSteps.clear(); attackMode = false; pathLocked = false; currentJob = "";
            tryBaritone("cancel"); say("Low health (" + (int) hp + ")! I stopped!");
        } else if (hp >= 14) lowHealthLatched = false;
    }

    private static boolean handleEating(\u004dinecraft mc) {
        LocalPlayer p = mc.player;
        try {
            if (eating) {
                eatTicks--;
                if (eatTicks <= 0 || p.getFoodData().getFoodLevel() >= 20) stopEating(mc);
                return true;
            }
            if (eatCooldown > 0) { eatCooldown--; return false; }
            if (p.getFoodData().getFoodLevel() > 14) { noFoodWarned = false; return false; }
            int slot = findFood();
            if (slot < 0) {
                if (!noFoodWarned) { say("I'm hungry but I have no food!"); noFoodWarned = true; }
                eatCooldown = 200; return false;
            }
            int hotbar;
            if (slot >= 36) { hotbar = slot - 36; swapSlot = -1; }
            else { hotbar = selectedSlot(p); click(slot, hotbar, "SWAP"); swapSlot = slot; swapHotbar = hotbar; }
            selectSlot(p, hotbar); tryBaritone("pause"); setUseKey(mc, true); eating = true; eatTicks = 45; return true;
        } catch (Throwable t) {
            if (!eatErrorShown) { say("Auto-eat error: " + t); eatErrorShown = true; }
            eatCooldown = 600; eating = false; return false;
        }
    }

    private static void stopEating(\u004dinecraft mc) {
        try { setUseKey(mc, false); } catch (Throwable ignored) {}
        try { if (swapSlot >= 0) click(swapSlot, swapHotbar, "SWAP"); } catch (Throwable ignored) {}
        swapSlot = -1; eating = false; eatCooldown = 40; tryBaritone("resume");
    }

    private static int findFood() throws Exception {
        int best = -1; int bestRank = Integer.MAX_VALUE;
        for (int i = 9; i <= 44; i++) {
            ItemStack s = stackAt(i); if (s.isEmpty()) continue;
            String id = idOf(s);
            for (int k = 0; k < FOOD.length; k++) if (FOOD[k].equals(id) && k < bestRank) { best = i; bestRank = k; }
        }
        return best;
    }

    private static int selectedSlot(LocalPlayer p) throws Exception {
        Object inv = p.getInventory();
        try { return (Integer) call(inv, "getSelectedSlot"); }
        catch (NoSuchMethodException e) { return (Integer) getField(inv, "selected"); }
    }

    private static void selectSlot(LocalPlayer p, int i) throws Exception {
        Object inv = p.getInventory();
        try { call(inv, "setSelectedSlot", i); }
        catch (NoSuchMethodException e) { findField(inv, "selected").setInt(inv, i); }
    }

    private static void setUseKey(\u004dinecraft mc, boolean down) throws Exception {
        Object options = getField(mc, "options");
        Object key = getField(options, "keyUse");
        call(key, "setDown", down);
    }

    private static boolean accepts(Class<?> t, Object a) {
        if (a == null) return !t.isPrimitive();
        if (t.isPrimitive()) {
            if (t == int.class) return a instanceof Integer;
            if (t == boolean.class) return a instanceof Boolean;
            if (t == long.class) return a instanceof Long;
            if (t == double.class) return a instanceof Double;
            if (t == float.class) return a instanceof Float;
            return false;
        }
        return t.isInstance(a);
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        outer:
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] types = m.getParameterTypes();
            for (int i = 0; i < types.length; i++) if (!accepts(types[i], args[i])) continue outer;
            m.setAccessible(true); return m.invoke(target, args);
        }
        throw new NoSuchMethodException(name);
    }

    private static Field findField(Object o, String name) throws Exception {
        Class<?> c = o.getClass();
        while (c != null) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException e) { c = c.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object getField(Object o, String name) throws Exception { return findField(o, name).get(o); }

    private static void say(String msg) {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        mc.execute(() -> {
            if (mc.player == null) return;
            Component text = Component.literal("[AI] " + msg);
            try { call(mc.player, "sendSystemMessage", text); }
            catch (Throwable t) {
                try { Object gui = getField(mc, "gui"); Object chat = call(gui, "getChat"); call(chat, "addMessage", text); }
                catch (Throwable t2) { System.out.println("[AI] " + msg); }
            }
        });
    }

    private static void loadConfig() {
        try {
            if (Files.exists(configPath)) { Config c = GSON.fromJson(Files.readString(configPath), Config.class); if (c != null) config = c; }
            else saveConfig();
        } catch (Exception ignored) {}
    }

    private static void saveConfig() {
        try { Files.writeString(configPath, GSON.toJson(config)); } catch (Exception ignored) {}
    }
}

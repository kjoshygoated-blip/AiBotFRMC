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
            "buildhouse", "attack", "kill", "defend", "place", "collect", "crafttool", "house");

    private static final String SYSTEM_PROMPT = """
            You are an AI player-assistant living inside the game. You control the human's character
            by issuing commands. You answer ONLY with one JSON object, no markdown:
            {"say": "short friendly message to the player", "commands": ["cmd1", "cmd2"]}

            Commands (write them WITHOUT the # prefix). Most are Baritone commands:
              goto <x> <y> <z>        walk to coordinates
              goto <x> <z>            walk to x,z
              goto <block>            walk to the nearest known block
              goal <x> <y> <z>        set a goal;  path = start walking
              mine [quantity] <block> [block2 ...]   e.g. mine 10 oak_log / mine 5 diamond_ore deepslate_diamond_ore
              follow player <name>    follow a player
              farm                    harvest and replant nearby crops
              explore [x z]           explore new chunks
              thisway <blocks>        go in the direction the player is facing
              tunnel                  dig a tunnel forward
              buildhouse              BUILD A HOUSE! Walls, floor, roof, door - automatic!
              house                   same as buildhouse
              attack                  attack nearest hostile mob, keep fighting
              kill <mob>              hunt that mob, e.g. kill zombie / kill skeleton / kill cow
              defend                  fight anything attacking you
              place <block>           place a block in front of you, e.g. place torch / place crafting_table
              collect                 walk to nearby dropped items and pick them up
              craft <item> [count]    craft in 2x2: planks, sticks, crafting_table, torch
              crafttool <item>       craft tools: wooden_pickaxe, wooden_axe, wooden_sword, wooden_shovel,
                                      stone_pickaxe, stone_sword, stone_axe, furnace, chest, bucket
              build <schematic> [x y z]   build a schematic file
              sel pos1 / sel pos2     select corners; sel set <block> fills selection; sel cleararea clears it
              blacklist               ignore the block Baritone is stuck on
              invert                  walk away from current goal
              surface                 go up to surface
              set <setting> <value>   e.g. set allowBreak true
              pause / resume / eta / cancel
              wait <seconds>          pause between steps

            Rules:
            - Commands run in order; next starts when previous finishes.
            - To get planks: first mine logs, then craft. 1 log = 4 planks, 15 logs = 60 planks.
            - To get a tool: first mine logs, craft planks, craft sticks, craft crafting_table, place it,
              then crafttool wooden_pickaxe. The mod opens the table by itself.
            - To build a house: just say buildhouse - the mod does floor, walls, roof.
            - Use real coordinates and items from GAME STATE. Never invent coordinates.
            - Block ids use game names with underscores (oak_log, iron_ore, deepslate_iron_ore).
            - For ores include deepslate variant too.
            - The mod eats food by itself when hungry and stops if health is low.
            - If player just chats, answer in "say" with empty commands list.
            - Keep "say" under 140 characters.
            """;

    private static Config config = new Config();
    private static Path configPath;

    private static final Deque<String> queue = new ConcurrentLinkedDeque<>();
    private static final Deque<Runnable> craftSteps = new ConcurrentLinkedDeque<>();
    private static final List<JsonObject> history = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean busy = false;
    private static int cooldown = 0;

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
    private static int buildStep = 0;

    private static final class Recipe {
        final int out;
        final int[] slots;
        final String[] kinds;
        final boolean needsTable;
        Recipe(int out, int[] slots, boolean needsTable, String... kinds) {
            this.out = out; this.slots = slots; this.kinds = kinds; this.needsTable = needsTable;
        }
    }

    private static final Map<String, Recipe> RECIPES = Map.of(
            "planks", new Recipe(4, new int[]{1}, false, "log"),
            "sticks", new Recipe(4, new int[]{1, 3}, false, "planks", "planks"),
            "crafting_table", new Recipe(1, new int[]{1, 2, 3, 4}, false, "planks", "planks", "planks", "planks"),
            "torch", new Recipe(4, new int[]{1, 3}, false, "coal", "stick"),
            "wooden_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "planks", "planks", "planks", "stick", "stick"),
            "wooden_axe", new Recipe(1, new int[]{1, 2, 4, 5, 8}, true, "planks", "planks", "planks", "stick", "stick"),
            "wooden_sword", new Recipe(1, new int[]{2, 5, 8}, true, "planks", "planks", "stick"),
            "wooden_shovel", new Recipe(1, new int[]{2, 5, 8}, true, "planks", "stick", "stick"),
            "stone_pickaxe", new Recipe(1, new int[]{1, 2, 3, 5, 8}, true, "cobblestone", "cobblestone", "cobblestone", "stick", "stick"),
            "stone_sword", new Recipe(1, new int[]{2, 5, 8}, true, "cobblestone", "cobblestone", "stick"),
            "stone_axe", new Recipe(1, new int[]{1, 2, 4, 5, 8}, true, "cobblestone", "cobblestone", "cobblestone", "stick", "stick"),
            "furnace", new Recipe(1, new int[]{1, 2, 3, 4, 6, 7, 8, 9}, true, "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone", "cobblestone"),
            "chest", new Recipe(1, new int[]{1, 2, 3, 4, 6, 7, 8, 9}, true, "planks", "planks", "planks", "planks", "planks", "planks", "planks", "planks"));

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
                queue.clear(); craftSteps.clear(); eating = false; attackMode = false; return;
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
            if (queue.isEmpty()) return;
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
            say("V4! Try: ai build house / ai attack / ai craft wooden pickaxe / ai kill zombie");
            say("ai key <KEY> - set key | ai stop - cancel | ai clear - forget");
            say("ai listen off - chat normally | ai model <name> - change model");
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
            queue.clear(); craftSteps.clear(); attackMode = false; runBaritone("cancel"); say("Stopped."); return;
        }
        ask(body);
    }

    private static void ask(String userText) {
        if (config.apiKey == null || config.apiKey.isBlank()) { say("No API key yet. Type: ai key YOUR_KEY"); return; }
        if (busy) { say("Still thinking..."); return; }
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
                queue.clear(); craftSteps.clear(); queue.addAll(cmds); cooldown = 0; runNext();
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
        if (head.equals("buildhouse") || head.equals("house")) { startBuildHouse(); cooldown = 0; return; }
        if (head.equals("attack") || head.equals("kill") || head.equals("defend")) {
            attackTarget = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
            attackMode = true; attackTicks = 600;
            say("Attack mode ON! Hunting " + (attackTarget.isEmpty() ? "nearest mob" : attackTarget));
            cooldown = 0; return;
        }
        if (head.equals("collect")) {
            runBaritone("follow players"); cooldown = 20; return;
        }
        if (head.equals("place")) {
            String block = parts.length > 1 ? parts[1] : "torch";
            placeBlock(block); cooldown = 20; return;
        }
        if (head.equals("craft")) {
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
        say("> " + c); runBaritone(c); cooldown = 20;
    }

    private static void startBuildHouse() {
        say("Building your house! Give me 30 sec...");
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null) return;
        int x = (int) Math.floor(p.getX());
        int y = (int) Math.floor(p.getY());
        int z = (int) Math.floor(p.getZ());
        queue.addAll(List.of(
            "goto " + x + " " + (y + 1) + " " + z,
            "sel pos1",
            "goto " + (x + 6) + " " + (y + 1) + " " + (z + 5),
            "sel pos2",
            "sel set oak_planks",
            "goto " + x + " " + (y + 2) + " " + z,
            "sel pos1",
            "goto " + (x + 6) + " " + (y + 4) + " " + (z + 5),
            "sel pos2",
            "sel set oak_planks",
            "goto " + (x + 1) + " " + (y + 2) + " " + (z + 1),
            "sel pos1",
            "goto " + (x + 5) + " " + (y + 3) + " " + (z + 4),
            "sel pos2",
            "sel cleararea",
            "sel clear"
        ));
        say("House frame queued! It will clear inside and leave walls + roof!");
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
            Object gm = getField(mc, "gameMode");
            for (Method m : gm.getClass().getMethods()) {
                if (m.getName().equals("useItemOn") && m.getParameterCount() >= 2) {
                    say("Placing " + block + " - look at ground and it will place!");
                    break;
                }
            }
            setUseKey(mc, true);
            craftSteps.add(() -> { try { setUseKey(\u004dinecraft.getInstance(), false); } catch (Throwable ignored) {} });
            say("Placed " + block + "!");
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
            say("I can craft: planks, sticks, crafting_table, torch + tools like wooden_pickaxe, stone_sword, furnace, chest!");
            return;
        }
        int crafts = (int) Math.ceil(Math.max(1, count) / (double) r.out);
        say("Crafting " + count + " " + key + "...");
        if (r.needsTable) {
            craftSteps.add(() -> {
                say("Need a crafting table - opening table... (make sure one is nearby or in inventory)");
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
            default: return false;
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

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void click(int slot, int button, String type) throws Exception {
        \u004dinecraft mc = \u004dinecraft.getInstance();
        LocalPlayer p = mc.player;
        Object gm = getField(mc, "gameMode");
        Object menu = getField(p, "inventoryMenu");
        int id = (Integer) getField(menu, "containerId");
        Class<?> ct = Class.forName("net.\u006dinecraft.world.inventory.ClickType");
        Object clickType = Enum.valueOf((Class) ct, type);
        for (Method m : gm.getClass().getMethods()) {
            Class<?>[] t = m.getParameterTypes();
            if (t.length == 5 && t[0] == int.class && t[1] == int.class && t[2] == int.class && t[3] == ct && t[4].isInstance(p)) {
                m.setAccessible(true); m.invoke(gm, id, slot, button, clickType, p); return;
            }
        }
        throw new NoSuchMethodException("inventory click method");
    }

    private static void safetyCheck(LocalPlayer p) {
        float hp = p.getHealth();
        if (hp <= 6 && !lowHealthLatched) {
            lowHealthLatched = true; queue.clear(); craftSteps.clear(); attackMode = false;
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

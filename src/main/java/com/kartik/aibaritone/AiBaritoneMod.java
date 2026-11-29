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
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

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
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * AI Baritone: type anything in chat (T). A Gemini AI reads it, then drives
 * the Baritone mod (through reflection) to actually do it.
 */
public class AiBaritoneMod implements ClientModInitializer {

    static class Config {
        String apiKey = "";
        String model = "gemini-2.5-flash";
        String name = "ai";
        boolean listenAll = true;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    private static final Set<String> ALLOWED = Set.of(
            "goto", "goal", "path", "mine", "follow", "farm", "explore", "cancel", "stop",
            "thisway", "tunnel", "pause", "resume", "eta", "wait", "build", "schematic",
            "sel", "selection", "click", "blacklist", "invert", "come", "surface", "top",
            "set", "reset", "proc", "find", "wp", "saveall", "loadall", "version");

    private static final String SYSTEM_PROMPT = """
            You are an AI player-assistant living inside Minecraft. You control the human's character
            by issuing Baritone commands (the same commands the player could type after the # prefix).
            You answer ONLY with one JSON object, no markdown:
            {"say": "short friendly message to the player", "commands": ["cmd1", "cmd2"]}

            Commands (write them WITHOUT the # prefix):
              goto <x> <y> <z>        walk to coordinates
              goto <x> <z>            walk to x,z
              goto <block>            walk to the nearest known block, e.g. goto crafting_table
              goal <x> <y> <z>        set a goal;  path = start walking to the goal
              mine [quantity] <block> [block2 ...]   e.g. mine 10 oak_log   /  mine 5 diamond_ore deepslate_diamond_ore
              follow player <name>    follow a player;  follow players = follow anyone
              farm                    harvest and replant nearby crops
              explore [x z]           explore new chunks
              thisway <blocks>        go in the direction the player is facing
              tunnel                  dig a tunnel forward
              build <schematic> [x y z]   build a schematic file
              sel pos1 / sel pos2     select corners (current position);  sel set <block> fills the selection;
                                      sel cleararea clears it;  sel clear removes the selection
              blacklist               ignore the block that Baritone is stuck on
              invert                  walk away from the current goal
              surface                 go up to the surface
              set <setting> <value>   change a Baritone setting, e.g. set allowBreak true, set allowPlace true,
                                      set allowSprint true, set allowParkour true
              pause / resume / eta
              cancel                  stop whatever is happening
              wait <seconds>          pause between steps (handled by the mod)
            Any other real Baritone command is allowed too, but only use commands you are sure exist.

            Rules:
            - Commands run in order; the next one starts when the previous finishes.
            - Use real coordinates and items from GAME STATE. Never invent coordinates.
            - Block ids use minecraft names with underscores (oak_log, iron_ore, deepslate_iron_ore, coal_ore).
            - For ores include the deepslate variant too.
            - You can only do what Baritone can do: walk, mine, farm, follow, explore, build schematics.
              You cannot craft, fight, eat, open menus or chat. If asked for something outside that,
              say so honestly in "say" and do the closest useful thing (for example mine the materials).
            - If the player just chats or asks a question, answer in "say" with an empty commands list.
            - Keep "say" under 140 characters.
            """;

    private static Config config = new Config();
    private static Path configPath;

    private static final Deque<String> queue = new ConcurrentLinkedDeque<>();
    private static final List<JsonObject> history = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean busy = false;
    private static int cooldown = 0;

    @Override
    public void onInitializeClient() {
        configPath = FabricLoader.getInstance().getConfigDir().resolve("aibaritone.json");
        loadConfig();

        ClientSendMessageEvents.ALLOW_CHAT.register(AiBaritoneMod::handleChat);

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null) {
                queue.clear();
                return;
            }
            if (cooldown > 0) {
                cooldown--;
                return;
            }
            if (queue.isEmpty()) return;
            if (!baritoneIdle()) return;
            runNext();
        });
    }

    // ---------------------------------------------------------------- chat

    /** Returns true to let the message go to the server, false to swallow it. */
    private static boolean handleChat(String message) {
        String msg = message.trim();
        if (msg.startsWith("#")) return true; // Baritone's own commands, leave alone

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
        return false; // never sent to the server (keeps your API key private too)
    }

    private static void handleBody(String body) {
        String lower = body.toLowerCase(Locale.ROOT);

        if (body.isEmpty() || lower.equals("help")) {
            say("§eJust type what you want§f - the AI does it with Baritone");
            say("§eai key <GEMINI_KEY>§f - set your Google AI Studio key");
            say("§eai stop§f - cancel everything   §eai clear§f - forget chat history");
            say("§eai listen off§f - chat normally again   §eai listen on§f - AI hears all chat");
            say("§eai model <name>§f - change Gemini model   §e#command§f - plain Baritone");
            return;
        }
        if (lower.startsWith("key ")) {
            config.apiKey = body.substring(4).trim();
            saveConfig();
            say("§aAPI key saved.");
            return;
        }
        if (lower.startsWith("model ")) {
            config.model = body.substring(6).trim();
            saveConfig();
            say("§aModel set to " + config.model);
            return;
        }
        if (lower.equals("listen on") || lower.equals("listen off")) {
            config.listenAll = lower.endsWith("on");
            saveConfig();
            say(config.listenAll ? "§aListening to all chat (type 'ai listen off' to chat normally)."
                    : "§aOnly answering when you say 'ai ...'.");
            return;
        }
        if (lower.equals("clear")) {
            history.clear();
            say("§aMemory cleared.");
            return;
        }
        if (lower.equals("stop") || lower.equals("cancel")) {
            queue.clear();
            runBaritone("cancel");
            say("§cStopped.");
            return;
        }
        ask(body);
    }

    // ---------------------------------------------------------------- AI

    private static void ask(String userText) {
        if (config.apiKey == null || config.apiKey.isBlank()) {
            say("§cNo API key yet. Type: ai key YOUR_GOOGLE_AI_STUDIO_KEY");
            return;
        }
        if (busy) {
            say("§7Still thinking about the last thing...");
            return;
        }
        final String state = buildGameState();
        busy = true;
        say("§7thinking...");
        Thread t = new Thread(() -> {
            try {
                callGemini(userText, state);
            } catch (Exception e) {
                say("§cAI error: " + e.getMessage());
            } finally {
                busy = false;
            }
        }, "ai-baritone-http");
        t.setDaemon(true);
        t.start();
    }

    private static void callGemini(String userText, String state) throws Exception {
        JsonObject root = new JsonObject();

        JsonObject sys = new JsonObject();
        JsonArray sysParts = new JsonArray();
        sysParts.add(textPart(SYSTEM_PROMPT));
        sys.add("parts", sysParts);
        root.add("systemInstruction", sys);

        JsonArray contents = new JsonArray();
        synchronized (history) {
            for (JsonObject h : history) contents.add(h);
        }
        contents.add(content("user", "GAME STATE:\n" + state + "\n\nPLAYER SAYS: " + userText));
        root.add("contents", contents);

        JsonObject gen = new JsonObject();
        gen.addProperty("responseMimeType", "application/json");
        gen.addProperty("temperature", 0.4);
        root.add("generationConfig", gen);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/"
                        + config.model + ":generateContent"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", config.apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(root)))
                .build();

        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        JsonObject body = JsonParser.parseString(res.body()).getAsJsonObject();

        if (res.statusCode() != 200) {
            String err = body.has("error") ? body.getAsJsonObject("error").get("message").getAsString()
                    : ("HTTP " + res.statusCode());
            say("§cGemini said: " + err);
            return;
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
                else say("§7(skipped unsupported command: " + first + ")");
            }
        }

        // remember the conversation (short)
        synchronized (history) {
            history.add(content("user", userText));
            history.add(content("model", text));
            while (history.size() > 12) history.remove(0);
        }

        if (!say.isBlank()) say(say);

        if (!cmds.isEmpty()) {
            Minecraft.getInstance().execute(() -> {
                queue.clear();
                queue.addAll(cmds);
                cooldown = 0;
                runNext();
            });
        }
    }

    private static JsonObject textPart(String text) {
        JsonObject p = new JsonObject();
        p.addProperty("text", text);
        return p;
    }

    private static JsonObject content(String role, String text) {
        JsonObject c = new JsonObject();
        c.addProperty("role", role);
        JsonArray parts = new JsonArray();
        parts.add(textPart(text));
        c.add("parts", parts);
        return c;
    }

    // ---------------------------------------------------------------- game state

    private static String buildGameState() {
        final String[] out = {"(not in a world)"};
        Minecraft mc = Minecraft.getInstance();
        Runnable r = () -> {
            try {
                LocalPlayer p = mc.player;
                if (p == null) return;
                StringBuilder sb = new StringBuilder();
                sb.append("Player: ").append(p.getName().getString()).append('\n');
                sb.append("Position: ").append((int) Math.floor(p.getX())).append(' ')
                        .append((int) Math.floor(p.getY())).append(' ')
                        .append((int) Math.floor(p.getZ())).append('\n');
                sb.append("Dimension: ").append(p.level().dimension()).append('\n');
                sb.append("Health: ").append((int) p.getHealth())
                        .append("  Hunger: ").append(p.getFoodData().getFoodLevel()).append('\n');

                TreeMap<String, Integer> inv = new TreeMap<>();
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    ItemStack s = p.getInventory().getItem(i);
                    if (s.isEmpty()) continue;
                    String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                    inv.merge(id, s.getCount(), Integer::sum);
                }
                sb.append("Inventory: ").append(inv.isEmpty() ? "empty" : inv.toString()).append('\n');

                if (mc.level != null) {
                    List<String> others = new ArrayList<>();
                    for (var other : mc.level.players()) {
                        if (other == p) continue;
                        others.add(other.getName().getString());
                    }
                    sb.append("Other players nearby: ").append(others.isEmpty() ? "none" : others).append('\n');
                }
                out[0] = sb.toString();
            } catch (Throwable t) {
                out[0] = "(could not read game state: " + t.getMessage() + ")";
            }
        };
        if (mc.isSameThread()) {
            r.run();
        } else {
            // read state on the game thread and wait for it
            final Object lock = new Object();
            final boolean[] done = {false};
            mc.execute(() -> {
                r.run();
                synchronized (lock) {
                    done[0] = true;
                    lock.notifyAll();
                }
            });
            synchronized (lock) {
                long end = System.currentTimeMillis() + 3000;
                while (!done[0] && System.currentTimeMillis() < end) {
                    try {
                        lock.wait(100);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            }
        }
        return out[0];
    }

    // ---------------------------------------------------------------- queue + Baritone

    private static void runNext() {
        String c = queue.poll();
        if (c == null) return;
        String[] parts = c.split("\\s+");
        if (parts[0].equalsIgnoreCase("wait")) {
            int secs = 3;
            try {
                if (parts.length > 1) secs = Math.max(1, Math.min(60, Integer.parseInt(parts[1])));
            } catch (NumberFormatException ignored) {
            }
            cooldown = secs * 20;
            return;
        }
        say("§8> " + c);
        runBaritone(c);
        cooldown = 20; // give Baritone a second to take control before we check "idle"
    }

    private static void runBaritone(String command) {
        try {
            Object b = primaryBaritone();
            Object cm = call(b, "getCommandManager");
            call(cm, "execute", command);
        } catch (ClassNotFoundException e) {
            queue.clear();
            say("§cBaritone is not installed! Put a Baritone jar for your Minecraft version in your mods folder.");
        } catch (Throwable t) {
            Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
            say("§cBaritone error: " + c);
        }
    }

    private static boolean baritoneIdle() {
        try {
            Object b = primaryBaritone();
            Object pcm = call(b, "getPathingControlManager");
            Object opt = call(pcm, "mostRecentInControl");
            return opt instanceof Optional<?> o && o.isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    private static Object primaryBaritone() throws Exception {
        Class<?> api = Class.forName("baritone.api.BaritoneAPI");
        Object provider = api.getMethod("getProvider").invoke(null);
        return call(provider, "getPrimaryBaritone");
    }

    /** Calls a public method by name + argument types, so we don't need Baritone at compile time. */
    private static Object call(Object target, String name, Object... args) throws Exception {
        outer:
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] types = m.getParameterTypes();
            for (int i = 0; i < types.length; i++) {
                if (!types[i].isInstance(args[i])) continue outer;
            }
            m.setAccessible(true);
            return m.invoke(target, args);
        }
        throw new NoSuchMethodException(name);
    }

    // ---------------------------------------------------------------- helpers

    private static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player == null) return;
            Component text = Component.literal("§b[AI] §f" + msg);
            try {
                call(mc.player, "sendSystemMessage", text);
            } catch (Throwable t) {
                try {
                    Object gui = Minecraft.class.getField("gui").get(mc);
                    Object chat = call(gui, "getChat");
                    call(chat, "addMessage", text);
                } catch (Throwable t2) {
                    System.out.println("[AI] " + msg);
                }
            }
        });
    }

    private static void loadConfig() {
        try {
            if (Files.exists(configPath)) {
                Config c = GSON.fromJson(Files.readString(configPath), Config.class);
                if (c != null) config = c;
            } else {
                saveConfig();
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveConfig() {
        try {
            Files.writeString(configPath, GSON.toJson(config));
        } catch (Exception ignored) {
        }
    }
}

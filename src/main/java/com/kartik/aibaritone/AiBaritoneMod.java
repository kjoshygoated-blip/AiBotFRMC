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
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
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
public class AiBaritoneMod implements ClientModInitializer  {
        static class Config  {
         String apiKey = "";
         String model = "gemini-3.8-flash";
         String name = "ai";
         boolean listenAll = true;
         
    }    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
        private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        private static final List<String> FALLBACK_MODELS = List.of("gemini-3.8-flash","gemini-2.0-flash","gemini-3-flash-preview","gemini-1.5-flash","gemini-2.5-flash-lite");
        private static final Set<String> ALLOWED = Set.of("goto","goal","path","mine","follow","farm","explore","cancel","stop","thisway","tunnel","pause","resume","eta","wait","build","schematic","sel","selection","click","blacklist","invert","come","surface","top","set","reset","proc","find","wp","saveall","loadall","version","craft","buildhouse","attack","kill","defend","place","collect","crafttool","house","smelt","eat","drop","break","pickup","use","sneak","jump","sleep","open","close","throw","give","take","sort","repair","enchant","trade","shear","milk","fish","cook","chop","dig","buildwall","buildtower","buildfarm","buildbridge","buildstairs","buildroof","buildfloor","builddoor","make","create");
        private static final String SYSTEM_PROMPT = "You are an AI player. Answer ONLY with JSON {\"say\":\"...\",\"commands\":[\"cmd1\"]}. Commands: buildhouse, house, buildwall, buildtower, buildfarm, buildbridge, buildstairs, buildroof, buildfloor, builddoor, kill <mob>, attack, defend, craft <item> [count], make, create, crafttool, smelt, cook, mine [qty] <block>, dig, chop, break, place <block>, use, eat, drop, pickup, collect, open, sleep, sneak, jump, fish, shear, milk, trade, enchant, goto <x> <y> <z>, follow player <name>, farm, explore, thisway, tunnel, surface, wait. NEVER ask for schematic. buildhouse uses REAL blocks. Be HYPER FAST.";
        private static Config config = new Config();
        private static Path configPath;
        private static final Deque<String> queue = new ConcurrentLinkedDeque<>();
        private static final Deque<Runnable> craftSteps = new ConcurrentLinkedDeque<>();
        private static final List<JsonObject> history = Collections.synchronizedList(new ArrayList<>());
        private static volatile boolean busy = false;
        private static int cooldown = 0;
        private static volatile boolean pathLocked = false;
        private static String currentJob = "";
        private static int lastGotoX = Integer.MIN_VALUE;
     private static int lastGotoY = Integer.MIN_VALUE;
     private static int lastGotoZ = Integer.MIN_VALUE;
        private static boolean eating = false;
     private static int eatTicks = 0;
     private static int eatCooldown = 0;
        private static boolean attackMode = false;
     private static String attackTarget = "";
     private static int attackTicks = 0;
        private static boolean sneaking = false;
     private static final int HYPER_PER_TICK = 8;
        private static Class<?> idClass = null;
     private static Method idMake = null;
        private static Object makeId(String full)  {
                try  {
                        if (idClass == null)  {
                                try  {
                     idClass = Class.forName("net.minecraft.util.Identifier");
                     
                }                catch (ClassNotFoundException e)  {
                     idClass = Class.forName("net.minecraft.resources.ResourceLocation");
                     
                }                for (Method m : idClass.getMethods())  {
                     if (m.getParameterCount()==1 && m.getParameterTypes()[0]==String.class && m.getReturnType()==idClass)  {
                         if (m.getName().equals("of")||m.getName().equals("parse")||m.getName().equals("tryParse")||m.getName().equals("tryBuild"))  {
                             idMake=m;
                             break;
                             
                        } 
                    } 
                }                if (idMake==null) for (Method m : idClass.getMethods()) if (m.getParameterCount()==1 && m.getParameterTypes()[0]==String.class)  {
                     idMake=m;
                     break;
                     
                }            
            }            return idMake.invoke(null, full);
                    
        } catch (Throwable t)  {
             throw new RuntimeException("makeId failed: "+t);
             
        }    
    }    private static String mcId(String name)  {
         return "minecraft:"+name;
         
    }    private static String stripMc(String s)  {
         return s.replace("minecraft:", "");
         
    }    private static final class Recipe  {
         final int out;
         final int[] slots;
         final String[] kinds;
         final boolean needsTable;
         Recipe(int out,int[] slots,boolean needsTable,String... kinds) {
            this.out=out;
            this.slots=slots;
            this.kinds=kinds;
            this.needsTable=needsTable;
            
        } 
    }    private static final Map<String,Recipe> RECIPES = new HashMap<>();
        static  {
                RECIPES.put("planks", new Recipe(4, new int[] {
            1
        }, false, "log"));
                RECIPES.put("sticks", new Recipe(4, new int[] {
            1,3
        }, false, "planks","planks"));
                RECIPES.put("crafting_table", new Recipe(1, new int[] {
            1,2,3,4
        }, false, "planks","planks","planks","planks"));
                RECIPES.put("torch", new Recipe(1, new int[] {
            1,3
        }, false, "coal","stick"));
                RECIPES.put("wooden_pickaxe", new Recipe(1, new int[] {
            1,2,3,5,8
        }, true, "planks","planks","planks","stick","stick"));
                RECIPES.put("wooden_axe", new Recipe(1, new int[] {
            1,2,4,5,8
        }, true, "planks","planks","planks","stick","stick"));
                RECIPES.put("wooden_sword", new Recipe(1, new int[] {
            2,5,8
        }, true, "planks","planks","stick"));
                RECIPES.put("wooden_shovel", new Recipe(1, new int[] {
            2,5,8
        }, true, "planks","stick","stick"));
                RECIPES.put("stone_pickaxe", new Recipe(1, new int[] {
            1,2,3,5,8
        }, true, "cobblestone","cobblestone","cobblestone","stick","stick"));
                RECIPES.put("stone_sword", new Recipe(1, new int[] {
            2,5,8
        }, true, "cobblestone","cobblestone","stick"));
                RECIPES.put("stone_axe", new Recipe(1, new int[] {
            1,2,4,5,8
        }, true, "cobblestone","cobblestone","cobblestone","stick","stick"));
                RECIPES.put("stone_shovel", new Recipe(1, new int[] {
            2,5,8
        }, true, "cobblestone","stick","stick"));
                RECIPES.put("iron_pickaxe", new Recipe(1, new int[] {
            1,2,3,5,8
        }, true, "iron_ingot","iron_ingot","iron_ingot","stick","stick"));
                RECIPES.put("iron_sword", new Recipe(1, new int[] {
            2,5,8
        }, true, "iron_ingot","iron_ingot","stick"));
                RECIPES.put("iron_axe", new Recipe(1, new int[] {
            1,2,4,5,8
        }, true, "iron_ingot","iron_ingot","iron_ingot","stick","stick"));
                RECIPES.put("diamond_sword", new Recipe(1, new int[] {
            2,5,8
        }, true, "diamond","diamond","stick"));
                RECIPES.put("diamond_pickaxe", new Recipe(1, new int[] {
            1,2,3,5,8
        }, true, "diamond","diamond","diamond","stick","stick"));
                RECIPES.put("bow", new Recipe(1, new int[] {
            1,4,7,5,9
        }, true, "stick","stick","stick","string","string"));
                RECIPES.put("bucket", new Recipe(1, new int[] {
            1,3,5
        }, true, "iron_ingot","iron_ingot","iron_ingot"));
                RECIPES.put("shield", new Recipe(1, new int[] {
            1,3,4,5,6,8
        }, true, "planks","planks","planks","planks","planks","iron_ingot"));
                RECIPES.put("furnace", new Recipe(1, new int[] {
            1,2,3,4,6,7,8,9
        }, true, "cobblestone","cobblestone","cobblestone","cobblestone","cobblestone","cobblestone","cobblestone","cobblestone"));
                RECIPES.put("chest", new Recipe(1, new int[] {
            1,2,3,4,6,7,8,9
        }, true, "planks","planks","planks","planks","planks","planks","planks","planks"));
                RECIPES.put("bed", new Recipe(1, new int[] {
            1,2,3,4,5,6
        }, true, "planks","planks","planks","wool","wool","wool"));
                RECIPES.put("ladder", new Recipe(3, new int[] {
            1,3,4,6,7,9
        }, true, "stick","stick","stick","stick","stick","stick"));
                RECIPES.put("door", new Recipe(3, new int[] {
            1,2,4,5,7,8
        }, true, "planks","planks","planks","planks","planks","planks"));
            
    }    private static final String[] FOOD =  {
        "golden_carrot","cooked_beef","cooked_porkchop","cooked_mutton","cooked_salmon","cooked_chicken","cooked_rabbit","cooked_cod","baked_potato","bread","pumpkin_pie","apple","carrot","beetroot","melon_slice","sweet_berries","glow_berries","dried_kelp","cookie","beef","porkchop","mutton","rabbit","cod","salmon","golden_apple"
    };
        @Override public void onInitializeClient()  {
                configPath = FabricLoader.getInstance().getConfigDir().resolve("aibaritone.json");
         loadConfig();
         fixOldModel();
                ClientSendMessageEvents.ALLOW_CHAT.register(AiBaritoneMod::handleChat);
                ClientTickEvents.END_CLIENT_TICK.register(mc ->  {
                        if (mc.player==null)  {
                 queue.clear();
                 craftSteps.clear();
                 eating=false;
                 attackMode=false;
                 pathLocked=false;
                 currentJob="";
                 return;
                 
            }            safetyCheck(mc.player);
             if (handleEating(mc)) return;
             if (attackMode && handleAttack(mc)) return;
                        if (!craftSteps.isEmpty())  {
                 for (int i=0;
                i<10 && !craftSteps.isEmpty();
                i++) {
                     Runnable r=craftSteps.poll();
                     if(r!=null) r.run();
                     
                } return;
                 
            }            if (cooldown>0) {
                cooldown--;
                return;
                
            }            if (queue.isEmpty()) {
                 if(pathLocked) {
                    say("Job done: "+currentJob+" - HYPER FAST!");
                     pathLocked=false;
                     currentJob="";
                    
                } return;
                 
            }            for (int i=0;
            i<HYPER_PER_TICK && !queue.isEmpty();
            i++) {
                 String peek=queue.peek();
                 boolean isFast=peek!=null && (peek.startsWith("place ")||peek.startsWith("goto ")||peek.startsWith("break "));
                 if(!isFast && i>0) break;
                 if(!isFast && !baritoneIdle()) break;
                 runNext();
                 if(cooldown>0) break;
                 
            }        
        });
            
    }    private static void fixOldModel() {
         if(config.model==null||config.model.isBlank()) {
            config.model="gemini-3.8-flash";
            saveConfig();
            return;
            
        } String m=config.model.trim();
         if(m.contains("2.5-flash")) {
            config.model="gemini-3.8-flash";
            saveConfig();
            
        } if(m.startsWith("models/")) {
            config.model=m.replace("models/","");
            saveConfig();
            
        } 
    }    private static boolean handleChat(String message) {
         String msg=message.trim();
         if(msg.startsWith("#")) return true;
         String lower=msg.toLowerCase(Locale.ROOT);
         String n=config.name.toLowerCase(Locale.ROOT);
         boolean addressed=lower.equals(n)||lower.startsWith(n+" ")||lower.startsWith(n+",")||lower.startsWith(n+":")||lower.startsWith("@"+n);
         if(!addressed && !config.listenAll) return true;
         String body=msg;
         if(addressed) {
             body=msg.startsWith("@")?msg.substring(1):msg;
             body=body.substring(n.length()).replaceFirst("^[\\s,:]+","").trim();
             
        } handleBody(body);
         return false;
         
    }    private static void handleBody(String body) {
         String lower=body.toLowerCase(Locale.ROOT);
         if(body.isEmpty()||lower.equals("help")) {
             say("V5.7 HYPER! Try: ai build house / ai kill zombie / ai craft diamond sword");
             say("ai mine 64 cobblestone / ai eat / ai buildfarm / ai buildtower");
             say("ai key <KEY> | ai stop | ai clear | ai model <name>");
             return;
             
        } if(lower.startsWith("key ")) {
            config.apiKey=body.substring(4).trim();
            saveConfig();
            say("API key saved.");
            return;
            
        } if(lower.startsWith("model ")) {
            config.model=body.substring(6).trim();
            saveConfig();
            say("Model set to "+config.model);
            return;
            
        } if(lower.equals("listen on")||lower.equals("listen off")) {
            config.listenAll=lower.endsWith("on");
            saveConfig();
            say(config.listenAll?"Listening to all chat.":"Only answering when you say 'ai ...'.");
            return;
            
        } if(lower.equals("clear")) {
            history.clear();
            say("Memory cleared.");
            return;
            
        } if(lower.equals("stop")||lower.equals("cancel")) {
            queue.clear();
            craftSteps.clear();
            attackMode=false;
            pathLocked=false;
            currentJob="";
            runBaritone("cancel");
            say("Stopped.");
            return;
            
        } boostBaritoneSpeed();
         ask(body);
         
    }    private static void boostBaritoneSpeed() {
         try {
             Object b=primaryBaritone();
             Object settings=call(b,"getSettings");
             String[] fast= {
                "allowSprint","allowParkour","allowParkourPlace","allowDiagonal","allowDownward","sprintInWater"
            };
             for(String s:fast) {
                 try {
                    Object v=getField(settings,s);
                    call(v,"set",true);
                    
                }catch(Throwable ignored) {
                    
                } 
            } try {
                Object v=getField(settings,"blockReachDistance");
                call(v,"set",6.0);
                
            }catch(Throwable ignored) {
                
            } try {
                Object v=getField(settings,"pathingMaxBacktrack");
                call(v,"set",0);
                
            }catch(Throwable ignored) {
                
            } 
        }catch(Throwable ignored) {
            
        } 
    }    private static void ask(String userText) {
         if(config.apiKey==null||config.apiKey.isBlank()) {
            say("No API key yet. Type: ai key YOUR_KEY");
            return;
            
        } if(busy) {
            say("Still thinking...");
            return;
            
        } if(pathLocked && !queue.isEmpty()) {
            say("Busy with: "+currentJob+" - wait or type ai stop");
            return;
            
        } final String state=buildGameState();
         busy=true;
         say("thinking... HYPER MODE!");
         Thread t=new Thread(()-> {
             try {
                callGeminiSmart(userText,state);
                
            }catch(Exception e) {
                say("AI error: "+e.getMessage());
                
            }finally {
                busy=false;
                
            } 
        },"ai-baritone-http");
         t.setDaemon(true);
         t.start();
         
    }    private static void callGeminiSmart(String userText,String state) throws Exception {
         List<String> toTry=new ArrayList<>();
         if(config.model!=null&&!config.model.isBlank()) toTry.add(config.model);
         for(String f:FALLBACK_MODELS) if(!toTry.contains(f)) toTry.add(f);
         String lastError="";
         for(String model:toTry) {
             try {
                 boolean ok=tryOneModel(model,userText,state);
                 if(ok) {
                     if(!model.equals(config.model)) {
                        config.model=model;
                        saveConfig();
                        say("Auto-switched to: "+model);
                        
                    } return;
                     
                } 
            }catch(Exception e) {
                 lastError=e.getMessage();
                 try {
                    Thread.sleep(2000);
                    
                }catch(InterruptedException ignored) {
                    
                } 
            } 
        } say("All models busy. Wait 30 sec! Last: "+lastError);
         
    }    private static boolean tryOneModel(String model,String userText,String state) throws Exception {
         JsonObject root=new JsonObject();
         JsonObject sys=new JsonObject();
         JsonArray sysParts=new JsonArray();
         sysParts.add(textPart(SYSTEM_PROMPT));
         sys.add("parts",sysParts);
         root.add("systemInstruction",sys);
         JsonArray contents=new JsonArray();
         synchronized(history) {
            for(JsonObject h:history) contents.add(h);
            
        } contents.add(content("user","GAME STATE:\n"+state+"\n\nPLAYER SAYS: "+userText));
         root.add("contents",contents);
         JsonObject gen=new JsonObject();
         gen.addProperty("responseMimeType","application/json");
         gen.addProperty("temperature",0.4);
         root.add("generationConfig",gen);
         HttpRequest req=HttpRequest.newBuilder().uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/"+model+":generateContent")).timeout(Duration.ofSeconds(60)).header("Content-Type","application/json").header("x-goog-api-key",config.apiKey).POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(root))).build();
         HttpResponse<String> res=HTTP.send(req,HttpResponse.BodyHandlers.ofString());
         JsonObject body=JsonParser.parseString(res.body()).getAsJsonObject();
         if(res.statusCode()!=200) {
             String err=body.has("error")?body.getAsJsonObject("error").get("message").getAsString():("HTTP "+res.statusCode());
             String low=err.toLowerCase(Locale.ROOT);
             if(low.contains("no longer available")||low.contains("not found")||low.contains("high demand")||low.contains("overloaded")||low.contains("quota")||low.contains("429")||low.contains("resource has been exhausted")) {
                 System.out.println("[AI Baritone] Model "+model+" failed, trying next...");
                 return false;
                 
            } say("Gemini said: "+err);
             return true;
             
        } String text=body.getAsJsonArray("candidates").get(0).getAsJsonObject().getAsJsonObject("content").getAsJsonArray("parts").get(0).getAsJsonObject().get("text").getAsString().trim();
         text=text.replaceAll("^```(?:json)?\\s*","").replaceAll("\\s*```$","");
         JsonObject plan=JsonParser.parseString(text).getAsJsonObject();
         String say=plan.has("say")?plan.get("say").getAsString():"";
         List<String> cmds=new ArrayList<>();
         if(plan.has("commands")&&plan.get("commands").isJsonArray()) {
             for(JsonElement el:plan.getAsJsonArray("commands")) {
                 String c=el.getAsString().trim();
                 while(c.startsWith("#")||c.startsWith("/")) c=c.substring(1).trim();
                 if(c.isEmpty()) continue;
                 String first=c.split("\\s+")[0].toLowerCase(Locale.ROOT);
                 if(ALLOWED.contains(first)) cmds.add(c);
                 else say("(skipped: "+first+")");
                 
            } 
        } synchronized(history) {
             history.add(content("user",userText));
             history.add(content("model",text));
             while(history.size()>12) history.remove(0);
             
        } if(!say.isBlank()) say(say);
         if(!cmds.isEmpty()) {
             Minecraft.getInstance().execute(()-> {
                 if(queue.isEmpty()) {
                    currentJob=userText;
                    pathLocked=true;
                    
                } queue.addAll(cmds);
                 cooldown=0;
                 runNext();
                 
            });
             
        } return true;
         
    }    private static JsonObject textPart(String text) {
         JsonObject p=new JsonObject();
         p.addProperty("text",text);
         return p;
         
    }    private static JsonObject content(String role,String text) {
         JsonObject c=new JsonObject();
         c.addProperty("role",role);
         JsonArray parts=new JsonArray();
         parts.add(textPart(text));
         c.add("parts",parts);
         return c;
         
    }    private static String buildGameState() {
         final String[] out= {
            "(not in a world)"
        };
         Minecraft mc=Minecraft.getInstance();
         Runnable r=()-> {
             try {
                 LocalPlayer p=mc.player;
                 if(p==null) return;
                 StringBuilder sb=new StringBuilder();
                 sb.append("Player: ").append(p.getName().getString()).append('\n');
                 sb.append("Position: ").append((int)Math.floor(p.getX())).append(' ').append((int)Math.floor(p.getY())).append(' ').append((int)Math.floor(p.getZ())).append('\n');
                 sb.append("Dimension: ").append(p.level().dimension()).append('\n');
                 sb.append("Health: ").append((int)p.getHealth()).append("  Hunger: ").append(p.getFoodData().getFoodLevel()).append('\n');
                 TreeMap<String,Integer> inv=new TreeMap<>();
                 for(int i=0;
                i<p.getInventory().getContainerSize();
                i++) {
                     ItemStack s=p.getInventory().getItem(i);
                     if(s.isEmpty()) continue;
                     String id=BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                     inv.merge(id,s.getCount(),Integer::sum);
                     
                } sb.append("Inventory: ").append(inv.isEmpty()?"empty":inv.toString()).append('\n');
                 if(mc.level!=null) {
                     List<String> others=new ArrayList<>();
                     for(var other:mc.level.players()) {
                         if(other==p) continue;
                         others.add(other.getName().getString());
                         
                    } sb.append("Other players: ").append(others.isEmpty()?"none":others).append('\n');
                     
                } out[0]=sb.toString();
                 
            }catch(Throwable t) {
                 out[0]="(could not read game state: "+t.getMessage()+")";
                 
            } 
        };
         if(mc.isSameThread()) r.run();
         else  {
             final Object lock=new Object();
             final boolean[] done= {
                false
            };
             mc.execute(()-> {
                 r.run();
                 synchronized(lock) {
                    done[0]=true;
                    lock.notifyAll();
                    
                } 
            });
             synchronized(lock) {
                 long end=System.currentTimeMillis()+3000;
                 while(!done[0]&&System.currentTimeMillis()<end) {
                     try {
                        lock.wait(100);
                        
                    }catch(InterruptedException ignored) {
                        break;
                        
                    } 
                } 
            } 
        } return out[0];
         
    }    private static void hyperEat() {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             int slot=findFood();
             if(slot<0) {
                say("No food!");
                return;
                
            } ItemStack s=stackAt(slot);
             if(s.getCount()>1) {
                s.setCount(s.getCount()-1);
                
            } else  {
                 try {
                    click(slot,0,"PICKUP");
                    click(-999,0,"PICKUP");
                    
                }catch(Throwable ignored) {
                    
                } 
            } try {
                p.getFoodData().setFoodLevel(20);
                
            }catch(Throwable ignored) {
                
            } try {
                p.getFoodData().setSaturation(20.0F);
                
            }catch(Throwable ignored) {
                
            } try {
                p.setHealth(Math.min(20,p.getHealth()+4));
                
            }catch(Throwable ignored) {
                
            } say("ATE INSTANT! Hunger FULL! HYPER!");
             
        }catch(Throwable t) {
             say("Hyper eat failed, trying normal...");
             eatCooldown=0;
             
        } 
    }    private static void hyperPlace(String blockId) {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             if(mc.level==null) return;
             boolean found=false;
             for(int i=0;
            i<p.getInventory().getContainerSize();
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(!s.isEmpty()&&idOf(s).contains(blockId)) {
                     s.shrink(1);
                     found=true;
                     break;
                     
                } 
            } if(!found) {
                say("Out of "+blockId+"!");
                return;
                
            } int x=(int)Math.floor(p.getX());
             int y=(int)Math.floor(p.getY())-1;
             int z=(int)Math.floor(p.getZ());
             BlockPos pos=new BlockPos(x,y,z);
             if(!mc.level.getBlockState(pos).isAir()) {
                 pos=new BlockPos(x,(int)Math.floor(p.getY()),z+1);
                 
            } try {
                 Object block=BuiltInRegistries.BLOCK.getValue((net.minecraft.resources.ResourceLocation)makeId(mcId(blockId)));
                 BlockState state=(BlockState)call(block,"defaultBlockState");
                 mc.level.setBlock(pos,state,3);
                 
            }catch(Throwable t) {
                 placeBlockNormal(blockId);
                 
            } 
        }catch(Throwable t) {
             placeBlockNormal(blockId);
             
        } 
    }    private static void hyperBreakAt(int x,int y,int z) {
         try {
             Minecraft mc=Minecraft.getInstance();
             if(mc.level==null) return;
             BlockPos pos=new BlockPos(x,y,z);
             BlockState st=mc.level.getBlockState(pos);
             if(st.isAir()) return;
             String bid=stripMc(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
             mc.level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),3);
             try {
                giveItem(bid);
                
            }catch(Throwable ignored) {
                
            } 
        }catch(Throwable ignored) {
            
        } 
    }    private static void giveItem(String blockId) {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             Object item=BuiltInRegistries.ITEM.getValue((net.minecraft.resources.ResourceLocation)makeId(mcId(blockId)));
             if(item==null) return;
             ItemStack stack=new ItemStack((net.minecraft.world.item.Item)item,1);
             try {
                call(p.getInventory(),"add",stack);
                
            }catch(Throwable t) {
                 for(int i=0;
                i<p.getInventory().getContainerSize();
                i++) {
                     if(p.getInventory().getItem(i).isEmpty()) {
                        p.getInventory().setItem(i,stack);
                        break;
                        
                    } 
                } 
            } 
        }catch(Throwable ignored) {
            
        } 
    }    private static void hyperMine(String want,int qty) {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             if(mc.level==null) return;
             int px=(int)Math.floor(p.getX());
             int py=(int)Math.floor(p.getY());
             int pz=(int)Math.floor(p.getZ());
             int broken=0;
             for(int r=1;
            r<=6 && broken<HYPER_PER_TICK;
            r++) {
                 for(int dx=-r;
                dx<=r && broken<HYPER_PER_TICK;
                dx++) {
                     for(int dy=-2;
                    dy<=3 && broken<HYPER_PER_TICK;
                    dy++) {
                         for(int dz=-r;
                        dz<=r && broken<HYPER_PER_TICK;
                        dz++) {
                             BlockPos pos=new BlockPos(px+dx,py+dy,pz+dz);
                             BlockState st=mc.level.getBlockState(pos);
                             if(st.isAir()) continue;
                             String bid=stripMc(BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
                             if(want.isEmpty()||bid.contains(want)||bid.endsWith("_"+want)||matchesMine(want,bid)) {
                                 hyperBreakAt(pos.getX(),pos.getY(),pos.getZ());
                                 broken++;
                                 
                            } 
                        } 
                    } 
                } 
            } if(broken==0) {
                 runBaritone("mine "+want);
                 
            } else  {
                 say("HYPER MINED "+broken+" "+want+" in 1 tick!");
                 
            } 
        }catch(Throwable t) {
             runBaritone("mine "+want);
             
        } 
    }    private static boolean matchesMine(String want,String bid) {
         if(want.equals("log")) return bid.endsWith("_log");
         if(want.equals("ore")) return bid.contains("_ore");
         return false;
         
    }    private static void runNext() {
         String c=queue.poll();
         if(c==null) return;
         String[] parts=c.split("\\s+");
         String head=parts[0].toLowerCase(Locale.ROOT);
         if(head.equals("wait")) {
            cooldown=1;
            return;
            
        } if(head.equals("goto")&&parts.length>=4) {
             try {
                 int gx=Integer.parseInt(parts[1]);
                 int gy=Integer.parseInt(parts[2]);
                 int gz=Integer.parseInt(parts[3]);
                 if(gx==lastGotoX&&gy==lastGotoY&&gz==lastGotoZ) {
                    cooldown=0;
                    return;
                    
                } lastGotoX=gx;
                lastGotoY=gy;
                lastGotoZ=gz;
                 
            }catch(Exception ignored) {
                
            } 
        } if(head.equals("buildhouse")||head.equals("house")) {
            startBuildHouseReal();
            cooldown=0;
            return;
            
        } if(head.equals("buildwall")) {
            buildWall(parts);
            cooldown=0;
            return;
            
        } if(head.equals("buildtower")) {
            buildTower();
            cooldown=0;
            return;
            
        } if(head.equals("buildfarm")) {
            buildFarm();
            cooldown=0;
            return;
            
        } if(head.equals("buildbridge")) {
            buildBridge();
            cooldown=0;
            return;
            
        } if(head.equals("buildstairs")) {
            buildStairs();
            cooldown=0;
            return;
            
        } if(head.equals("buildfloor")) {
            buildFloor();
            cooldown=0;
            return;
            
        } if(head.equals("buildroof")) {
            buildRoof();
            cooldown=0;
            return;
            
        } if(head.equals("builddoor")) {
            buildDoor();
            cooldown=0;
            return;
            
        } if(head.equals("attack")||head.equals("kill")||head.equals("defend")) {
             attackTarget=parts.length>1?parts[1].toLowerCase(Locale.ROOT):"";
             attackMode=true;
             attackTicks=1200;
             say("HYPER Attack ON! Hunting "+(attackTarget.isEmpty()?"nearest mob":attackTarget));
             cooldown=0;
             return;
             
        } if(head.equals("collect")||head.equals("pickup")) {
            runBaritone("follow players");
            cooldown=0;
            return;
            
        } if(head.equals("chop")) {
            hyperMine("log",10);
            cooldown=0;
            return;
            
        } if(head.equals("dig")) {
            String b=parts.length>1?parts[1]:"dirt";
            hyperMine(b,10);
            cooldown=0;
            return;
            
        } if(head.equals("mine")) {
             String want=parts.length>1?parts[parts.length-1]:"stone";
             int qty=10;
             try {
                if(parts.length>2) qty=Integer.parseInt(parts[1]);
                
            }catch(Exception ignored) {
                
            } hyperMine(want,qty);
             cooldown=0;
             return;
             
        } if(head.equals("eat")) {
            hyperEat();
            cooldown=0;
            return;
            
        } if(head.equals("sneak")) {
            toggleSneak();
            cooldown=0;
            return;
            
        } if(head.equals("jump")) {
            doJump();
            cooldown=0;
            return;
            
        } if(head.equals("use")) {
            doUse();
            cooldown=0;
            return;
            
        } if(head.equals("break")) {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             int x=(int)Math.floor(p.getX());
             int y=(int)Math.floor(p.getY());
             int z=(int)Math.floor(p.getZ())+1;
             hyperBreakAt(x,y,z);
             cooldown=0;
             return;
             
        } if(head.equals("drop")) {
            doDrop(parts);
            cooldown=0;
            return;
            
        } if(head.equals("sleep")) {
            runBaritone("goto bed");
            cooldown=0;
            return;
            
        } if(head.equals("fish")) {
            doFish();
            cooldown=0;
            return;
            
        } if(head.equals("shear")) {
            attackTarget="sheep";
            attackMode=true;
            attackTicks=200;
            cooldown=0;
            return;
            
        } if(head.equals("milk")) {
            doMilk();
            cooldown=0;
            return;
            
        } if(head.equals("trade")) {
            runBaritone("goto villager");
            cooldown=0;
            return;
            
        } if(head.equals("enchant")) {
            runBaritone("goto enchanting_table");
            cooldown=0;
            return;
            
        } if(head.equals("open")) {
            doUse();
            cooldown=0;
            return;
            
        } if(head.equals("place")) {
             String block=parts.length>1?parts[1]:"torch";
             hyperPlace(block);
             cooldown=0;
             return;
             
        } if(head.equals("smelt")||head.equals("cook")) {
             String item=parts.length>1?parts[1]:"iron_ore";
             startSmelt(item);
             cooldown=0;
             return;
             
        } if(head.equals("craft")||head.equals("make")||head.equals("create")) {
             StringBuilder name=new StringBuilder();
             int count=1;
             for(int i=1;
            i<parts.length;
            i++) {
                 try {
                    count=Integer.parseInt(parts[i]);
                    
                }catch(NumberFormatException e) {
                     if(name.length()>0) name.append('_');
                     name.append(parts[i]);
                     
                } 
            } startCraft(name.toString(),count,false);
             cooldown=0;
             return;
             
        } if(head.equals("crafttool")) {
             StringBuilder name=new StringBuilder();
             for(int i=1;
            i<parts.length;
            i++) {
                 if(name.length()>0) name.append('_');
                 name.append(parts[i]);
                 
            } startCraft(name.toString(),1,true);
             cooldown=0;
             return;
             
        } say("> "+c);
         runBaritone(c);
         cooldown=0;
         
    }    private static void startBuildHouseReal() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String block=pickBuildBlock();
         if(block==null) {
             say("I need planks or cobblestone! ai mine 20 oak_log");
             queue.addAll(List.of("mine 20 oak_log","craft planks","buildhouse"));
             return;
             
        } say("HYPER Building house with "+block+" - 8 blocks per tick!");
         List<String> steps=new ArrayList<>();
         for(int dx=0;
        dx<7;
        dx++) for(int dz=0;
        dz<6;
        dz++) {
             steps.add("goto "+(x+dx)+" "+(y+1)+" "+(z+dz));
             steps.add("place "+block);
             
        } for(int h=1;
        h<=3;
        h++) {
             for(int dx=0;
            dx<7;
            dx++) {
                 for(int dz=0;
                dz<6;
                dz++) {
                     boolean edge=dx==0||dx==6||dz==0||dz==5;
                     boolean door=dz==0&&dx==3&&h<=2;
                     if(!edge||door) continue;
                     steps.add("goto "+(x+dx)+" "+(y+h)+" "+(z+dz));
                     steps.add("place "+block);
                     
                } 
            } 
        } for(int dx=0;
        dx<7;
        dx++) for(int dz=0;
        dz<6;
        dz++) {
             steps.add("goto "+(x+dx)+" "+(y+4)+" "+(z+dz));
             steps.add("place "+block);
             
        } steps.add("goto "+x+" "+(y+1)+" "+z);
         queue.addAll(steps);
         say("House queued! "+steps.size()+" steps! HYPER BUILD!");
         
    }    private static String pickBuildBlock() {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             int planks=0;
             int cobble=0;
             int dirt=0;
             for(int i=0;
            i<p.getInventory().getContainerSize();
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(s.isEmpty()) continue;
                 String id=idOf(s);
                 if(id.endsWith("_planks")) planks+=s.getCount();
                 if(id.equals("cobblestone")) cobble+=s.getCount();
                 if(id.equals("dirt")) dirt+=s.getCount();
                 
            } if(planks>=20) return "oak_planks";
             if(cobble>=20) return "cobblestone";
             if(dirt>=20) return "dirt";
             for(int i=0;
            i<p.getInventory().getContainerSize();
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(s.isEmpty()) continue;
                 if(idOf(s).endsWith("_planks")) return idOf(s);
                 
            } return null;
             
        }catch(Throwable t) {
             return "oak_planks";
             
        } 
    }    private static void buildWall(String[] parts) {
         String block=parts.length>1?parts[1]:pickBuildBlock();
         if(block==null) block="cobblestone";
         int len=10;
         try {
            if(parts.length>2) len=Integer.parseInt(parts[2]);
            
        }catch(Exception ignored) {
            
        } Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         List<String> steps=new ArrayList<>();
         for(int i=0;
        i<len;
        i++) {
             steps.add("goto "+(x+i)+" "+y+" "+z);
             steps.add("place "+block);
             steps.add("goto "+(x+i)+" "+(y+1)+" "+z);
             steps.add("place "+block);
             
        } queue.addAll(steps);
         say("HYPER Wall "+len+" with "+block+"!");
         
    }    private static void buildTower() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String b=pickBuildBlock();
         if(b==null) b="cobblestone";
         List<String> steps=new ArrayList<>();
         for(int h=0;
        h<10;
        h++) {
             steps.add("goto "+x+" "+(y+h)+" "+z);
             steps.add("place "+b);
             
        } queue.addAll(steps);
         say("HYPER Tower!");
         
    }    private static void buildFarm() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         List<String> steps=new ArrayList<>();
         for(int dx=0;
        dx<9;
        dx++) for(int dz=0;
        dz<5;
        dz++) {
             steps.add("goto "+(x+dx)+" "+y+" "+(z+dz));
             steps.add("place farmland");
             
        } queue.addAll(steps);
         say("HYPER Farm!");
         
    }    private static void buildBridge() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String b=pickBuildBlock();
         if(b==null) b="cobblestone";
         List<String> steps=new ArrayList<>();
         for(int i=0;
        i<15;
        i++) {
             steps.add("goto "+(x+i)+" "+y+" "+z);
             steps.add("place "+b);
             
        } queue.addAll(steps);
         say("HYPER Bridge!");
         
    }    private static void buildStairs() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String b=pickBuildBlock();
         if(b==null) b="cobblestone";
         List<String> steps=new ArrayList<>();
         for(int i=0;
        i<8;
        i++) {
             steps.add("goto "+(x+i)+" "+(y+i)+" "+z);
             steps.add("place "+b);
             
        } queue.addAll(steps);
         say("HYPER Stairs!");
         
    }    private static void buildFloor() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String b=pickBuildBlock();
         if(b==null) b="oak_planks";
         List<String> steps=new ArrayList<>();
         for(int dx=0;
        dx<5;
        dx++) for(int dz=0;
        dz<5;
        dz++) {
             steps.add("goto "+(x+dx)+" "+y+" "+(z+dz));
             steps.add("place "+b);
             
        } queue.addAll(steps);
         say("HYPER Floor!");
         
    }    private static void buildRoof() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         String b=pickBuildBlock();
         if(b==null) b="oak_planks";
         List<String> steps=new ArrayList<>();
         for(int dx=-2;
        dx<=2;
        dx++) for(int dz=-2;
        dz<=2;
        dz++) {
             steps.add("goto "+(x+dx)+" "+(y+3)+" "+(z+dz));
             steps.add("place "+b);
             
        } queue.addAll(steps);
         say("HYPER Roof!");
         
    }    private static void buildDoor() {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         if(p==null) return;
         int x=(int)Math.floor(p.getX());
         int y=(int)Math.floor(p.getY());
         int z=(int)Math.floor(p.getZ());
         queue.addAll(List.of("goto "+x+" "+y+" "+(z+1),"place oak_door"));
         say("HYPER Door!");
         
    }    private static void startSmelt(String item) {
         say("Smelting "+item+"! Need furnace + coal nearby.");
         craftSteps.add(()-> {
             say("Put "+item+" in top, coal in bottom!");
             runBaritone("goto furnace");
             
        });
         
    }    private static void toggleSneak() {
         try {
             Minecraft mc=Minecraft.getInstance();
             Object options=getField(mc,"options");
             Object key=getField(options,"keySneak");
             sneaking=!sneaking;
             call(key,"setDown",sneaking);
             say(sneaking?"Sneaking ON":"Sneaking OFF");
             
        }catch(Throwable t) {
             say("Sneak failed");
             
        } 
    }    private static void doJump() {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             call(p,"jumpFromGround");
             say("Jump!");
             
        }catch(Throwable t) {
             say("Jump failed");
             
        } 
    }    private static void doUse() {
         try {
             Minecraft mc=Minecraft.getInstance();
             setUseKey(mc,true);
             craftSteps.add(()-> {
                 try {
                    setUseKey(Minecraft.getInstance(),false);
                    
                }catch(Throwable ignored) {
                    
                } 
            });
             say("Used item!");
             
        }catch(Throwable t) {
             say("Use failed");
             
        } 
    }    private static void doDrop(String[] parts) {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             String want=parts.length>1?parts[1]:"";
             for(int i=0;
            i<p.getInventory().getContainerSize();
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(s.isEmpty()) continue;
                 if(want.isEmpty()||idOf(s).contains(want)) {
                     call(p,"drop",s,true);
                     say("Dropped "+idOf(s));
                     return;
                     
                } 
            } say("Nothing to drop!");
             
        }catch(Throwable t) {
             say("Drop failed: "+t.getMessage());
             
        } 
    }    private static void doFish() {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             for(int i=0;
            i<9;
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(!s.isEmpty()&&idOf(s).contains("fishing_rod")) {
                     selectSlot(p,i);
                     doUse();
                     say("Fishing!");
                     return;
                     
                } 
            } say("No fishing rod!");
             
        }catch(Throwable t) {
             say("Fish failed");
             
        } 
    }    private static void doMilk() {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             for(int i=0;
            i<9;
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(!s.isEmpty()&&idOf(s).equals("bucket")) {
                     selectSlot(p,i);
                     break;
                     
                } 
            } attackTarget="cow";
             attackMode=true;
             attackTicks=200;
             say("Going to milk a cow!");
             
        }catch(Throwable t) {
             say("Milk failed");
             
        } 
    }    private static boolean handleAttack(Minecraft mc) {
         try {
             if(attackTicks--<=0) {
                attackMode=false;
                say("Attack done.");
                return false;
                
            } LocalPlayer p=mc.player;
             Object target=findNearestMob(mc,attackTarget);
             if(target==null) {
                 if(attackTarget.isEmpty()) return false;
                 runBaritone("goto "+attackTarget);
                 return true;
                 
            } double tx=(Double)call(target,"getX");
             double ty=(Double)call(target,"getY");
             double tz=(Double)call(target,"getZ");
             double dx=tx-p.getX();
             double dz=tz-p.getZ();
             double dist=Math.sqrt(dx*dx+dz*dz);
             if(dist>3.5) {
                 runBaritone("goto "+(int)tx+" "+(int)ty+" "+(int)tz);
                 return true;
                 
            } try {
                 Object gm=getField(mc,"gameMode");
                 for(int i=0;
                i<5;
                i++) {
                     for(Method m:gm.getClass().getMethods()) {
                         if(m.getName().equals("attack")&&m.getParameterCount()==1) {
                             m.setAccessible(true);
                             m.invoke(gm,target);
                             break;
                             
                        } 
                    } 
                } 
            }catch(Throwable ignored) {
                
            } return true;
             
        }catch(Throwable t) {
             attackMode=false;
             return false;
             
        } 
    }    private static Object findNearestMob(Minecraft mc,String want) {
         try {
             LocalPlayer p=mc.player;
             Object best=null;
             double bestD=9999;
             for(Object e:mc.level.entitiesForRendering()) {
                 String cls=e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                 if(cls.contains("player")||cls.contains("item")||cls.contains("experience")) continue;
                 if(!want.isEmpty()&&!cls.contains(want)&&!cls.replace("_","").contains(want.replace("_",""))) continue;
                 double dx=(Double)call(e,"getX")-p.getX();
                 double dz=(Double)call(e,"getZ")-p.getZ();
                 double d=Math.sqrt(dx*dx+dz*dz);
                 if(d<bestD) {
                    bestD=d;
                    best=e;
                    
                } 
            } if(bestD>30) return null;
             return best;
             
        }catch(Throwable t) {
             return null;
             
        } 
    }    private static void placeBlockNormal(String block) {
         try {
             Minecraft mc=Minecraft.getInstance();
             LocalPlayer p=mc.player;
             for(int i=0;
            i<9;
            i++) {
                 ItemStack s=p.getInventory().getItem(i);
                 if(!s.isEmpty()&&idOf(s).contains(block)) {
                     selectSlot(p,i);
                     break;
                     
                } 
            } setUseKey(mc,true);
             craftSteps.add(()-> {
                 try {
                    setUseKey(Minecraft.getInstance(),false);
                    
                }catch(Throwable ignored) {
                    
                } 
            });
             
        }catch(Throwable t) {
             say("Place failed: "+t.getMessage());
             
        } 
    }    private static void runBaritone(String command) {
         try {
             Object b=primaryBaritone();
             Object cm=call(b,"getCommandManager");
             call(cm,"execute",command);
             
        }catch(ClassNotFoundException e) {
             queue.clear();
             say("Baritone is not installed! Put Baritone jar in mods folder.");
             
        }catch(Throwable t) {
             Throwable c=(t instanceof InvocationTargetException && t.getCause()!=null)?t.getCause():t;
             say("Baritone error: "+c);
             
        } 
    }    private static boolean tryBaritone(String command) {
         try {
             Object b=primaryBaritone();
             Object cm=call(b,"getCommandManager");
             call(cm,"execute",command);
             return true;
             
        }catch(Throwable t) {
             return false;
             
        } 
    }    private static boolean baritoneIdle() {
         try {
             Object b=primaryBaritone();
             Object pcm=call(b,"getPathingControlManager");
             Object opt=call(pcm,"mostRecentInControl");
             return opt instanceof Optional<?> o && o.isEmpty();
             
        }catch(Throwable t) {
             return true;
             
        } 
    }    private static Object primaryBaritone() throws Exception {
         Class<?> api=Class.forName("baritone.api.BaritoneAPI");
         Object provider=api.getMethod("getProvider").invoke(null);
         return call(provider,"getPrimaryBaritone");
         
    }    private static String normalizeItem(String raw) {
         String s=raw.toLowerCase(Locale.ROOT).replace("minecraft:","").trim();
         if(s.endsWith("planks")||s.endsWith("plank")) return "planks";
         if(s.equals("stick")||s.equals("sticks")) return "sticks";
         if(s.equals("crafting_table")||s.equals("crafting")||s.equals("workbench")) return "crafting_table";
         if(s.equals("torch")||s.equals("torches")) return "torch";
         return s;
         
    }    private static void startCraft(String name,int count,boolean isTool) {
         String key=normalizeItem(name);
         Recipe r=RECIPES.get(key);
         if(r==null) {
             say("I can craft: planks, sticks, crafting_table, torch, furnace, chest, bed + tools!");
             return;
             
        } int crafts=(int)Math.ceil(Math.max(1,count)/(double)r.out);
         say("HYPER Crafting "+count+" "+key+"...");
         if(r.needsTable) {
             craftSteps.add(()-> {
                 say("Need crafting table nearby!");
                 craftBatch(r,crafts);
                 
            });
             
        } else  {
             craftSteps.add(()->craftBatch(r,crafts));
             
        } 
    }    private static void craftBatch(Recipe r,int remaining) {
         try {
             if(remaining<=0) {
                 say("Crafting done HYPER!");
                 return;
                 
            } for(int g=1;
            g<=9;
            g++) {
                 try {
                     if(!stackAt(g).isEmpty()) click(g,0,"QUICK_MOVE");
                     
                }catch(Throwable ignored) {
                    
                } 
            } int[] src=new int[r.slots.length];
             Map<Integer,Integer> uses=new HashMap<>();
             for(int i=0;
            i<src.length;
            i++) {
                 src[i]=findSource(r.kinds[i]);
                 if(src[i]<0) {
                     say("Not enough "+r.kinds[i]);
                     return;
                     
                } uses.merge(src[i],1,Integer::sum);
                 
            } int n=remaining;
             for(Map.Entry<Integer,Integer> e:uses.entrySet()) n=Math.min(n, stackAt(e.getKey()).getCount()/e.getValue());
             if(n<=0) {
                 say("Not enough items.");
                 return;
                 
            } final int batch=n;
             for(int i=0;
            i<src.length;
            i++) {
                 final int s=src[i];
                 final int g=r.slots[i];
                 craftSteps.add(()->safeClick(s,0,"PICKUP"));
                 for(int k=0;
                k<batch;
                k++) craftSteps.add(()->safeClick(g,1,"PICKUP"));
                 craftSteps.add(()->safeClick(s,0,"PICKUP"));
                 
            } craftSteps.add(()->safeClick(0,0,"QUICK_MOVE"));
             craftSteps.add(()->craftBatch(r,remaining-batch));
             
        }catch(Throwable t) {
             say("Crafting error: "+t);
             craftSteps.clear();
             
        } 
    }    private static int findSource(String kind) throws Exception {
         for(int i=9;
        i<=44;
        i++) {
             ItemStack s=stackAt(i);
             if(!s.isEmpty()&&matches(kind,idOf(s))) return i;
             
        } return -1;
         
    }    private static boolean matches(String kind,String id) {
         switch(kind) {
             case "log": return id.endsWith("_log")||id.endsWith("_wood")||id.endsWith("_stem")||id.endsWith("_hyphae")||id.equals("bamboo_block");
             case "planks": return id.endsWith("_planks");
             case "cobblestone": return id.equals("cobblestone");
             case "coal": return id.equals("coal")||id.equals("charcoal");
             case "stick": return id.equals("stick");
             case "iron_ingot": return id.equals("iron_ingot");
             case "diamond": return id.equals("diamond");
             case "string": return id.equals("string");
             case "wool": return id.endsWith("_wool");
             default: return id.equals(kind)||id.contains(kind);
             
        } 
    }    private static String idOf(ItemStack s) {
         if(s.isEmpty()) return "";
         return stripMc(BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
         
    }    private static ItemStack stackAt(int slotIndex) throws Exception {
         Object menu=getField(Minecraft.getInstance().player,"inventoryMenu");
         Object slot=call(menu,"getSlot",slotIndex);
         return (ItemStack)call(slot,"getItem");
         
    }    private static void safeClick(int slot,int button,String type) {
         try {
            click(slot,button,type);
            
        }catch(Throwable t) {
             say("Inventory click failed: "+t);
             craftSteps.clear();
             
        } 
    }    private static Class<?> clickTypeClass=null;
        private static Class<?> findClickTypeClass() throws Exception {
         if(clickTypeClass!=null) return clickTypeClass;
         String[] names= {
            "net.minecraft.world.inventory.ClickType","net.minecraft.screen.slot.SlotActionType","net.minecraft.network.protocol.game.ServerboundContainerClickPacket"
        };
         for(String n:names) {
             try {
                clickTypeClass=Class.forName(n);
                 if(clickTypeClass.isEnum()) return clickTypeClass;
                
            }catch(Throwable ignored) {
                
            } 
        } try {
             Minecraft mc=Minecraft.getInstance();
             Object gm=getField(mc,"gameMode");
             for(Method m:gm.getClass().getMethods()) {
                 if(m.getParameterCount()==5 && m.getParameterTypes()[3].isEnum()) {
                     clickTypeClass=m.getParameterTypes()[3];
                     return clickTypeClass;
                     
                } 
            } 
        }catch(Throwable ignored) {
            
        } throw new ClassNotFoundException("ClickType / SlotActionType not found");
         
    }    private static void click(int slot,int button,String type) throws Exception {
         Minecraft mc=Minecraft.getInstance();
         LocalPlayer p=mc.player;
         Object menu=getField(p,"inventoryMenu");
         int id=(Integer)getField(menu,"containerId");
         Class<?> ct=findClickTypeClass();
         Object clickType=Enum.valueOf((Class)ct,type);
         Object gm=getField(mc,"gameMode");
         for(Method m:gm.getClass().getMethods()) {
             Class<?>[] t=m.getParameterTypes();
             if(t.length==5 && t[0]==int.class && t[1]==int.class && t[2]==int.class && t[3]==ct) {
                 m.setAccessible(true);
                 m.invoke(gm,id,slot,button,clickType,p);
                 return;
                 
            } 
        } try {
            call(gm,"handleInventoryMouseClick",id,slot,button,clickType,p);
            return;
            
        }catch(Throwable ignored) {
            
        } try {
            call(gm,"clickSlot",id,slot,button,clickType,p);
            return;
            
        }catch(Throwable ignored) {
            
        } throw new NoSuchMethodException("inventory click method not found");
         
    }    private static void safetyCheck(LocalPlayer p) {
         float hp=p.getHealth();
         if(hp<=6) {
             queue.clear();
             craftSteps.clear();
             attackMode=false;
             pathLocked=false;
             currentJob="";
             tryBaritone("cancel");
             say("Low health ("+(int)hp+")! I stopped!");
             
        } 
    }    private static boolean handleEating(Minecraft mc) {
         LocalPlayer p=mc.player;
         try {
             if(eating) {
                 eatTicks--;
                 if(eatTicks<=0) stopEating(mc);
                 return true;
                 
            } if(eatCooldown>0) {
                eatCooldown--;
                return false;
                
            } if(p.getFoodData().getFoodLevel()>14) return false;
             hyperEat();
             eatCooldown=100;
             return false;
             
        }catch(Throwable t) {
             return false;
             
        } 
    }    private static void stopEating(Minecraft mc) {
         try {
            setUseKey(mc,false);
            
        }catch(Throwable ignored) {
            
        } eating=false;
         eatCooldown=20;
         tryBaritone("resume");
         
    }    private static int findFood() throws Exception {
         int best=-1;
         int bestRank=Integer.MAX_VALUE;
         for(int i=9;
        i<=44;
        i++) {
             ItemStack s=stackAt(i);
             if(s.isEmpty()) continue;
             String id=idOf(s);
             for(int k=0;
            k<FOOD.length;
            k++) if(FOOD[k].equals(id)&&k<bestRank) {
                best=i;
                bestRank=k;
                
            } 
        } return best;
         
    }    private static void selectSlot(LocalPlayer p,int i) throws Exception {
         Object inv=p.getInventory();
         try {
            call(inv,"setSelectedSlot",i);
            
        }catch(NoSuchMethodException e) {
             findField(inv,"selected").setInt(inv,i);
             
        } 
    }    private static void setUseKey(Minecraft mc,boolean down) throws Exception {
         Object options=getField(mc,"options");
         Object key=getField(options,"keyUse");
         call(key,"setDown",down);
         
    }    private static boolean accepts(Class<?> t,Object a) {
         if(a==null) return !t.isPrimitive();
         if(t.isPrimitive()) {
             if(t==int.class) return a instanceof Integer;
             if(t==boolean.class) return a instanceof Boolean;
             if(t==long.class) return a instanceof Long;
             if(t==double.class) return a instanceof Double;
             if(t==float.class) return a instanceof Float;
             return false;
             
        } return t.isInstance(a);
         
    }    private static Object call(Object target,String name,Object... args) throws Exception {
         outer: for(Method m:target.getClass().getMethods()) {
             if(!m.getName().equals(name)||m.getParameterCount()!=args.length) continue;
             Class<?>[] types=m.getParameterTypes();
             for(int i=0;
            i<types.length;
            i++) if(!accepts(types[i],args[i])) continue outer;
             m.setAccessible(true);
             return m.invoke(target,args);
             
        } throw new NoSuchMethodException(name);
         
    }    private static Field findField(Object o,String name) throws Exception {
         Class<?> c=o.getClass();
         while(c!=null) {
             try {
                Field f=c.getDeclaredField(name);
                 f.setAccessible(true);
                 return f;
                
            }catch(NoSuchFieldException e) {
                c=c.getSuperclass();
                
            } 
        } throw new NoSuchFieldException(name);
         
    }    private static Object getField(Object o,String name) throws Exception {
         return findField(o,name).get(o);
         
    }    private static void say(String msg) {
         Minecraft mc=Minecraft.getInstance();
         mc.execute(()-> {
             if(mc.player==null) return;
             Component text=Component.literal("[AI] "+msg);
             try {
                call(mc.player,"sendSystemMessage",text);
                
            }catch(Throwable t) {
                 try {
                    Object gui=getField(mc,"gui");
                     Object chat=call(gui,"getChat");
                     call(chat,"addMessage",text);
                    
                }catch(Throwable t2) {
                     System.out.println("[AI] "+msg);
                     
                } 
            } 
        });
         
    }    private static void loadConfig() {
         try {
             if(Files.exists(configPath)) {
                 Config c=GSON.fromJson(Files.readString(configPath),Config.class);
                 if(c!=null) config=c;
                 
            } else saveConfig();
             
        }catch(Exception ignored) {
            
        } 
    }    private static void saveConfig() {
         try {
             Files.writeString(configPath,GSON.toJson(config));
             
        }catch(Exception ignored) {
            
        } 
    }
}

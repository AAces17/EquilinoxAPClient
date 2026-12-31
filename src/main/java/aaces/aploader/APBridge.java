package aaces.aploader;

import aaces.aploader.client.*;
import audio.SoundMaestro;
import basics.DisplayManager;
import blueprints.Blueprint;
import bottomBar.SpeedUi;
import breedingTraits.FloatTrait;
import breedingTraits.Trait;
import componentArchitecture.ComponentType;
import components.InformationComponent;
import events.EventData;
import events.EventManager;
import extraInfoGui.ExtraInfoContent;
import extraInfoGui.ExtraInfoGui;
import extraInfoGui.ExtraToolbarGui;
import fontRendering.Text;
import gameManaging.GameManager;
import gameManaging.GameState;
import gameMenu.DnaButtonGui;
import gameMenu.GameMenuBackground;
import gameMenu.GameMenuGui;
import gameMenu.MenuPanelGui;
import guiRendering.GuiRenderData;
import guis.GuiComponent;
import guis.GuiMaster;
import guis.GuiTexture;
import health.LifeCompBlueprint;
import instances.Entity;
import io.github.archipelagomw.APResult;
import io.github.archipelagomw.ClientStatus;
import languages.GameText;
import main.MainApp;
import mainGuis.*;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.util.vector.Vector3f;
import saves.SaveSlot;
import saves.Saves;
import session.GameMode;
import session.Session;
import session.SessionManager;
import sessionStats.Stats;
import shopping.BlueprintShopItem;
import shops.LockedRequirementUi;
import shops.ShopItem;
import taskUi.TaskInfoFrameUi;
import tasks.*;
import terrains.Terrain;
import terrains.TerrainVertex;
import textures.Texture;
import toolTips.ToolTipInfo;
import toolbar.SlideInPanel;
import toolbar.SlideInPanelSync;
import toolbar.Toolbar;
import unlockGuide.EvolveChainUi;
import userInterfaces.*;
import utils.BinaryReader;
import utils.BinaryWriter;
import utils.MyFile;
import world.Chunk;
import world.WorldConfigs;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

@SuppressWarnings("unchecked")
public class APBridge {

    private static final String modVersion = "0.3.0";

    public static String host = "";
    public static String slot = "";
    public static String password = "";

    public static long modVersionAtGeneration = modVersionToLong();

    public static boolean goaled = false;
    public static boolean serverKnowsWeGoaled = false;
    private static List<String> evolvedSpecies = new ArrayList<>();

    private static ItemManager itemManager = null;
    private static LocationManager locationManager = null;
    private static APClient client;

    private static boolean inGameInitialized = false;
    public static boolean saveLoaded = false;

    public static Texture AP_ICON;
    public static Texture AP_COLOR;
    public static Texture AP_RED;

    private static final HashSet<Integer> pendingRemovals = new HashSet<>();
    private static final int pendingRemovalsCap = 500;
    private static int ticksSinceLastClear = 0;

    public static Map<String, Float> maxBiomeLevels = new HashMap<>();
    private static final int biomeCheckAfterTicks = 500;
    private static int biomeTicker = biomeCheckAfterTicks;



    // ----------------------------------------------------------------
    // Methods called by transformers to overwrite/change game behavior
    // ----------------------------------------------------------------


    /// Called on game init. Stops the game from automatically loading the previous save.
    /// This is achieved by creating and loading a new world in an invisible SaveSlot (slot 11).
    /// If the game tries to save this dummy world, it throws an error (but does not crash).
    /// The game is prevented from saving this dummy session by {@link saveOverride}
    ///
    /// @param sm the SessionManager instance being intercepted
    public static void gameManagerInit(SessionManager sm) {
        //APAgent.log("DEBUG: GameManager.init() called");

        AP_ICON = initCustomTexture("archipelago-white-small.png");
        AP_COLOR = initCustomTexture("archipelago-color-icon.png");
        AP_RED = initCustomTexture("archipelago-red.png");
        SlotData.loadDefaults();

        try{
            Field SAVESField = SessionManager.class.getDeclaredField("SAVES");
            SAVESField.setAccessible(true);
            Saves SAVES = (Saves) SAVESField.get(sm);

            Constructor<SaveSlot> saveSlotConstructor = SaveSlot.class.getDeclaredConstructor(int.class, String.class, Saves.class);
            saveSlotConstructor.setAccessible(true);

            Method setSession = SessionManager.class.getDeclaredMethod("setSession", Session.class);
            setSession.setAccessible(true);

            SaveSlot newSaveSlot = saveSlotConstructor.newInstance(11, "Select/Create Your AP Save", SAVES);
            WorldConfigs configs = WorldConfigs.createDefault();
            setSession.invoke(sm, Session.createNewSession(newSaveSlot, configs, GameMode.NORMAL));
        } catch (Exception e) {
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();
        }
    }


    /// Called every game tick. The way the mod detects entering the game may need to be changed.
    public static void gameManagerUpdate() {
        if(GameManager.getGameState() != GameState.GAME_MENU && GameManager.getGameState() != GameState.SPLASH_SCREEN){
            if(!inGameInitialized){
                inGameInit();
            }
        }

        if(pendingRemovals.size() >= pendingRemovalsCap || ticksSinceLastClear > 1500){
            processRemovedEntities();
            //APAgent.log("Ticks since last clear: " + ticksSinceLastClear);
            ticksSinceLastClear = 0;
        }

        ticksSinceLastClear++;

        if(saveLoaded && inGameInitialized && SlotData.includeBiomeChecks()){
            biomeTicker++;
            if(biomeTicker > biomeCheckAfterTicks){
                biomeTicker = 0;
                processBiomeChecks();
            }
        }
    }


    /// Called when the main menu loads. Replaces the "New World" button
    /// with an Archipelago button.
    ///
    /// @param menuPanelGui the GUI we need to modify
    public static void menuPanelGuiInit(MenuPanelGui menuPanelGui){

        try{
            Field buttonsField = MenuPanelGui.class.getDeclaredField("buttons");
            Field gameMenuField = MenuPanelGui.class.getDeclaredField("gameMenu");
            Field superMenuField = MenuPanelGui.class.getDeclaredField("superMenu");
            Field newWorldButtonField = MenuPanelGui.class.getDeclaredField("newWorldButton");

            newWorldButtonField.setAccessible(true);
            superMenuField.setAccessible(true);
            gameMenuField.setAccessible(true);
            buttonsField.setAccessible(true);

            GameMenuGui gameMenu = (GameMenuGui) gameMenuField.get(menuPanelGui);
            GameMenuBackground superMenu = (GameMenuBackground) superMenuField.get(menuPanelGui);

            DnaButtonGui newWorldButton = (DnaButtonGui) newWorldButtonField.get(menuPanelGui);

            Method addButton = MenuPanelGui.class.getDeclaredMethod("addButton", int.class, GuiTexture.class, String.class, ClickListener.class);
            addButton.setAccessible(true);

            ClickListener cl = event -> {
                if (event.isLeftClick()) {
                    APAgent.log("Opening AP gui");
                    gameMenu.setNewSecondaryScreen(new ArchipelagoGui(gameMenu, superMenu));
                }
            };

            menuPanelGui.removeComponent(newWorldButton);

            DnaButtonGui APButton = (DnaButtonGui) addButton.invoke(menuPanelGui, 1, (new GuiImage(GuiRepository.LINES[3])).getTexture(), "New World (Archipelago)", cl);

            @SuppressWarnings("unchecked")
            List<DnaButtonGui> buttons = (List<DnaButtonGui>) buttonsField.get(menuPanelGui);

            buttons.add(APButton);
            buttons.remove(newWorldButton);

            buttonsField.set(menuPanelGui, buttons);

        } catch (Exception e){
            APAgent.log("Error adding AP button to the main menu!");
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();
        }
    }


    /// Adds the mod version to the game version on the main menu.
    ///
    /// @param gameMenuGui the GUI we need to modify
    public static void addVersionText(GameMenuGui gameMenuGui){
        Text text = Text.newText(MainApp.VERSION_STRING + " -- EqAP Version " + modVersion).setFontSize(UiSettings.LARGE_FONT).create();
        text.setColour(ColourPalette.MIDDLE_GREY);
        gameMenuGui.addText(text, 0.14F, 0.94F, 1.0F);
    }


    /// Called when GameManager.cleanup() runs.
    public static void onApplicationQuit(){
        APAgent.log("Cleaning up");
        APClient.tryDisconnect();
        processRemovedEntities();
    }


    /// Replaces the internal task completion handling. Used to prevent
    /// the game from distributing the normal rewards, and calls {@link trySendTaskCheck}
    /// to send the proper archipelago check.
    ///
    /// @param task the task completed
    public static void onTaskComplete(Task task){
        if(!saveLoaded) return;
        APAgent.log("task completed: " + task.name);

        SoundMaestro.playSystemSound(GuiSounds.CASH);

        try {
            Field stateField = Task.class.getDeclaredField("state");
            stateField.setAccessible(true);
            stateField.set(task, TaskState.COMPLETE);

            Field idField = Task.class.getDeclaredField("id");
            idField.setAccessible(true);
            int id = (int) idField.get(task);

            if (SlotData.getGoalCondition() == GoalType.COMPLETIONIST && task.name.equals("Completionist")){
                APAgent.log("Trying to send completionist goal");
                if(tryGoal()){
                    sendNotification("Goal Complete!", "You've completed every task!");
                } else {
                    sendNotification(
                            "Goal Complete; Failed to send",
                            "You've completed your goal condition, we failed to tell the server. Will try again on reconnect."
                    );
                }
            } else {
                trySendTaskCheck(task);
            }

            boolean distribute_cash_rewards = SlotData.tasksRewardDP();

            if(distribute_cash_rewards) {
                for (Reward reward : task.getRewards()) {
                    if (reward instanceof CashReward) {
                        reward.payOut();
                    }
                }
            }

            EventManager.TASK_COMPLETE.registerEvent(new EventData(), Integer.toString(id));
        } catch (Exception e) {
            APAgent.log("Error on task ("+task.name+") completion button!");
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();
        }

    }


    /// Replaces the listed rewards for completing a task with "Unlocks an Archipelago Item".
    ///
    /// @param taskInfoFrameUi the ui element we add the text to
    public static void rewardsPanelIntercept(TaskInfoFrameUi taskInfoFrameUi) {

        TitlePanelUi rewardPanel = new TitlePanelUi(GameText.getText(149), new GuiComponent() {
            @Override
            protected void updateGuiTexturePositions(Vector2f vector2f, Vector2f vector2f1) {
            }

            @Override
            protected void updateSelf() {
            }

            @Override
            protected void getGuiTextures(GuiRenderData guiRenderData) {
            }

            protected void init() {
                boolean showCashRewards = SlotData.tasksRewardDP();
                boolean completionist_goal = SlotData.getGoalCondition() == GoalType.COMPLETIONIST;
                try {
                    Field taskField = TaskInfoFrameUi.class.getDeclaredField("task");
                    taskField.setAccessible(true);
                    Task task = (Task) taskField.get(taskInfoFrameUi);

                    Text apRewardText;
                    if (completionist_goal && task.name.equals("Completionist")) {
                        apRewardText = Text.newText("- Goal Condition").setFontSize(UiSettings.NORM_FONT).indent().create();
                    } else {
                        apRewardText = Text.newText("- Unlocks an Archipelago Item").setFontSize(UiSettings.NORM_FONT).indent().create();
                    }
                    apRewardText.setColour(ColourPalette.WHITE);
                    addText(apRewardText, 0.0F, 0.0F, 1.0F);

                    if (!showCashRewards) return;

                    float textGap = 8.0F / (super.getScale().y * (float) DisplayManager.getUiHeight());
                    float yPos = textGap + apRewardText.getHeight() / super.getScale().y;

                    for(Reward reward : task.getRewards()){
                        if(reward instanceof CashReward){
                            Text text = Text.newText("- " + reward.getInfo()).setFontSize(UiSettings.NORM_FONT).indent().create();
                            text.setColour(ColourPalette.WHITE);
                            super.addText(text, 0.0F, yPos, 1.0F);
                        }
                    }

                } catch (Exception e) {
                    APAgent.log("Error replacing task rewards text");
                    APAgent.log("\t" + e.getMessage());
                    e.printStackTrace();
                }

            }
        });
        taskInfoFrameUi.addComponent(rewardPanel, ExtraToolbarGui.X_START, 0.6358824F, 1.0F - 2.0F * ExtraToolbarGui.X_START, 0.23F);
    }


    /// Called when a locked shop item is clicked on.
    /// Changes the displayed "unlock guide" on plants/animals to show that the
    /// item is in the multiworld, not locked behind a task. Still shows the normal
    /// evolution tree, since only base species are locked in the multiworld.
    ///
    /// @param extraInfoGui the existing GUI. We first close the old one, and then create our own
    /// @param item the shop item whose guide is being modified
    public static void reactToLockedClick(ExtraInfoGui extraInfoGui, BlueprintShopItem item){
        extraInfoGui.close();
        ExtraInfoContent c = new ExtraInfoContent() {
            @Override
            protected void updateGuiTexturePositions(Vector2f vector2f, Vector2f vector2f1) {
            }

            @Override
            protected void updateSelf() {
            }

            @Override
            protected void getGuiTextures(GuiRenderData guiRenderData) {
            }

            private float yPos = 0.0f;

            protected void init() {
                super.init();
                this.yPos += super.pixelsToRelativeY(25.0F);
                this.addLockImage();
                if (item.hasLinkedTask()) {
                    this.addAPSection(true);
                } else {
                    Blueprint baseSpecies = this.getBaseSpecies(item.getBlueprint());
                    BlueprintShopItem baseItem = (BlueprintShopItem)GameManager.getShops().getItem(baseSpecies.getId());
                    if (baseItem.isLocked()) {
                        this.addAPSection(false);
                    }

                    this.addEvolveSection(!baseItem.isLocked());
                }
            }
            private void addAPSection(boolean baseSpecies){
                Text text = Text.newText(baseSpecies ? "Find this species in the Multiworld!" : "Find this species' base species in the Multiworld!").center().setFontSize(UiSettings.NORM_FONT).create();
                text.setColour(ColourPalette.WHITE);
                super.addText(text, 0.0F, this.yPos, 1.0F);
                this.yPos += super.pixelsToRelativeY(120.0F);
            }
            private void addEvolveSection(boolean onlyEvolve) {
                this.addEvolveSectionTitle(onlyEvolve);
                EvolveChainUi chainUi = new EvolveChainUi(item.getBlueprint());
                super.addComponent(chainUi, 0.0F, this.yPos, 1.0F, 1.0F - this.yPos);
            }

            private void addEvolveSectionTitle(boolean onlyEvolve) {
                Text text = Text.newText(onlyEvolve ? GameText.getText(1121) : GameText.getText(1122)).center().setFontSize(UiSettings.NORM_FONT).create();
                text.setColour(ColourPalette.WHITE);
                super.addText(text, 0.0F, this.yPos, 1.0F);
                this.yPos += super.pixelsToRelativeY(35.0F);
            }
            private Blueprint getBaseSpecies(Blueprint blueprint) {
                LifeCompBlueprint lifeComp = (LifeCompBlueprint)blueprint.getComponent(ComponentType.LIFE);
                Blueprint parent = lifeComp.breedInfo.getParent();
                return parent != null ? this.getBaseSpecies(parent) : blueprint;
            }
            private void addLockImage() {
                GuiImage lockImage = new GuiImage(GuiRepository.LOCK_ICON);
                float height = super.pixelsToRelativeY(55.0F);
                super.addCenteredComponentX(lockImage, 0.5F, this.yPos, height);
                this.yPos += height + super.pixelsToRelativeY(10.0F);
            }
        };
        extraInfoGui.display(GameText.getText(1120), new ArrayList<>(), new ArrayList<>(), c);
    }


    /// Called when the game tries to save. We add the room/slot info, the
    /// received item index, and the queued-but-not-yet-sent location checks
    /// to the end of the save file.
    public static void saveAPState(BinaryWriter writer){
        APAgent.log("Trying to save the AP state of the game");
        try {
            writer.writeLong(modVersionToLong());
            writer.writeLong(modVersionAtGeneration);

            writer.writeString(host);
            writer.writeString(slot);
            writer.writeString(password);

            if(itemManager != null) {
                writer.writeInt(itemManager.getIndex());
                writer.writeInt(itemManager.getReceivedDpPerMinBonuses());
                writer.writeInt(itemManager.getTotalDpReceived());
            } else {
                writer.writeInt(0);
                writer.writeInt(0);
                writer.writeInt(0);
            }

            if(locationManager != null) {
                List<Integer> queue = new ArrayList<>(locationManager.getQueue());
                writer.writeInt(queue.size());

                for (int loc : queue) {
                    writer.writeInt(loc);
                }
            } else {
                writer.writeInt(0);
            }

            writer.writeBoolean(goaled);
            if (goaled) writer.writeBoolean(serverKnowsWeGoaled);

            writer.writeInt(evolvedSpecies.size());
            for(String species : evolvedSpecies) {
                writer.writeString(species);
            }

            SlotData.saveSlotData(writer);

            Map<String, Float> biomeLevels = new HashMap<>(maxBiomeLevels);
            writer.writeInt(biomeLevels.size());
            for(String biome : biomeLevels.keySet()) {
                writer.writeString(biome);
                writer.writeFloat(biomeLevels.get(biome));
            }

        } catch (IOException e) {
            APAgent.log("Couldn't save AP info!");
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();
        }
    }


    /// Called when the game tries to load a save file.
    /// Tries to load the previously saved AP things from a save file. If the save
    /// file does not contain the expected data, connecting to a room with this save file
    /// will result in every item being received again.
    public static void loadAPState(BinaryReader reader){
        APAgent.log("Trying to load saved ap info");
        try {
            // For save file format
            long versionLastSavedOn = reader.readLong();
            int[] versionNumbers = getVersionFromLong(versionLastSavedOn);
            String loadedModVersion = versionNumbers[0] + "." + versionNumbers[1] + "." + versionNumbers[2];
            boolean lastSavedOnLatestVersion = versionLastSavedOn == modVersionToLong();

            if(versionLastSavedOn >= 102) { // 0.1.2
                modVersionAtGeneration = reader.readLong();
            } else {
                modVersionAtGeneration = 101;
            }

            host = reader.readString();
            slot = reader.readString();
            password = reader.readString();

            int itemIndex = reader.readInt();

            int receivedDpPerMinBonuses = 0;
            int totalDpReceived = 0;

            if (versionLastSavedOn >= 200) { // 0.2.0
                receivedDpPerMinBonuses = reader.readInt();
                totalDpReceived = reader.readInt();
            }

            itemManager = new ItemManager(itemIndex, receivedDpPerMinBonuses, totalDpReceived);

            int numQueuedLocs = reader.readInt();
            locationManager = new LocationManager();
            for(int i = 0; i < numQueuedLocs; i++){
                locationManager.queueLocation(reader.readInt());
            }

            goaled = reader.readBoolean();
            if (goaled) serverKnowsWeGoaled = reader.readBoolean();

            if (versionLastSavedOn >= 200) { // 0.2.0
                evolvedSpecies.clear();
                int evolvedSpeciesCount = reader.readInt();
                for(int i = 0; i < evolvedSpeciesCount; i++){
                    evolvedSpecies.add(reader.readString());
                }
            }

            if (versionLastSavedOn >= 102) { // 0.1.2
                SlotData.loadSlotDataFromSave(reader, versionLastSavedOn);
            } else {
                SlotData.loadDefaults();
            }

            maxBiomeLevels.clear();
            if(versionLastSavedOn >= 300) { // 0.3.0
                int biomesCount = reader.readInt();
                for(int i = 0; i < biomesCount; i++){
                    String biome = reader.readString();
                    float value = reader.readFloat();
                    maxBiomeLevels.put(biome, value);
                }
            }

            APAgent.log("Trying to connect: host: "+host+", slot: "+slot+", password: "+password.replaceAll(".","*") + ", item index: "+itemManager.getIndex());
            client = APClient.tryConnect(host, slot, password, itemManager, locationManager, true);
        } catch (Exception e) {
            APAgent.log("couldn't load the saved state (this can happen if trying to load a world created without this mod installed)");
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();

            itemManager = new ItemManager(0, 0, 0);
            locationManager = new LocationManager();
            goaled = false;
            serverKnowsWeGoaled = false;
            SlotData.loadDefaults();
            maxBiomeLevels.clear();
            sendNotification("Couldn't Load Saved AP Info!", "Try connecting from the AP menu in the toolbar, or create a new world.", true);
        }
        saveLoaded = true;
    }


    /// Called when the SessionManager tries to save the currently loaded Session. Stops it from saving
    /// the dummy save created by {@link gameManagerInit} on startup. (Note, this doesn't apply to the autosave)
    ///
    /// @param session the Session we are trying to save
    /// @return true if the dummy Session is still the current session, or if a non-dummy current session successfully saves
    public static boolean saveOverride(Session session){
        if (saveLoaded) {
            return session.save();
        } else {
            return true;
        }
    }


    /// Called when the game tries to autosave.
    /// Stops the game from autosaving the dummy session created by {@link gameManagerInit} on startup.
    ///
    /// @param session The session trying to autosave
    public static void safeUpdateAutoSave(Session session){
        if (!saveLoaded) return;
        try {
            Method updateAutoSave = Session.class.getDeclaredMethod("updateAutoSave");
            updateAutoSave.setAccessible(true);
            updateAutoSave.invoke(session);
        } catch (Exception e){
            APAgent.log("Couldn't autosave!");
            APAgent.log("\t"+e.getMessage());
            e.printStackTrace();
        }
    }


    /// Called by the Evolution UI to test if we have enough dp to evolve. If "Free Evolution" is on,
    /// we make the UI think we have enough dp.
    public static int getDpCountForEvolution(){
        boolean freeEvolution = SlotData.freeEvolution();
        if(freeEvolution){
            return 999999999;
        } else {
            return GameManager.getSession().getStats().getDpCount();
        }
    }


    /// Called to determine how much dp to deduct on evolution, and what to display as the cost of evolution
    /// @param info The information component containing the original price
    /// @return `0` if "Free Evolution" is enabled, `info.getPrice()` otherwise
    public static int getEvolutionPrice(InformationComponent.InformationCompBlueprint info){
        boolean freeEvolution = SlotData.freeEvolution();
        if(freeEvolution){
            return 0;
        } else {
            return info.getPrice();
        }
    }


    /// Equilinox has lots of nested and abstract classes, so this can be used to try and find them
    public static void debug(){
        APAgent.log("debug() call placed inside method " + Thread.currentThread().getStackTrace()[2]);
        APAgent.log("which in turn was called by " + Thread.currentThread().getStackTrace()[3]);
    }


    /// Adds the ap button to the in-game toolbar
    /// @param toolbar the toolbar
    public static void addAPToolbarButton(Toolbar toolbar){
        try {
            Method addButton = Toolbar.class.getDeclaredMethod("addButton", Texture.class, float.class, ClickListener.class);
            addButton.setAccessible(true);

            TabButtonUi apButton;

            ClickListener cl = event -> {
                try {
                    Method checkCloseSlidePanel = Toolbar.class.getDeclaredMethod("checkCloseSlidePanel");
                    checkCloseSlidePanel.setAccessible(true);

                    Field panelSyncField = Toolbar.class.getDeclaredField("panelSync");
                    panelSyncField.setAccessible(true);
                    SlideInPanelSync panelSync = (SlideInPanelSync) panelSyncField.get(toolbar);

                    Field largePanelField = Toolbar.class.getDeclaredField("largePanel");
                    largePanelField.setAccessible(true);
                    SlideInPanel largePanel = (SlideInPanel) largePanelField.get(toolbar);

                    if(event.isToggleOn()) {
                        EquilinoxGuis.getExtraInfoGui().close();
                        panelSync.display(largePanel, new ArchipelagoToolbarGui(host, slot, password, itemManager, locationManager));
                    } else if (event.isToggleOff() && (boolean) checkCloseSlidePanel.invoke(toolbar)){
                        EquilinoxGuis.getExtraInfoGui().close();
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            apButton = (TabButtonUi) addButton.invoke(toolbar, AP_ICON, 0.94616F, cl);
            apButton.setToolTip(ToolTipInfo.newInfo("Archipelago Settings", "Manage/view the archipelago connection."));
        } catch (Exception e) {
            APAgent.log("Error adding AP Toolbar button");
            APAgent.log(e.getMessage());
        }
    }


    /// Called when trying to load an image. If it is one of ours, we handle it accordingly
    /// (ie, get the asset from the external "res" folder). If it is a game asset, just
    /// pass it through
    public static InputStream getFileInputStream(MyFile file) {
        //APAgent.log("Loading texture: " + file.getName());
        if(file.getPath().contains("archipelago")){

            APAgent.log("Loading AP texture: " + file.getPath());

            Path path;

            if(file.getPath().contains("/res/guis/")){
                path = Paths.get(file.getPath().replace("/res/guis/", "res/"));
            } else {
                path = Paths.get(file.getPath().substring(1)); // remove the leading /
            }

            try {
                if (Files.exists(path)){
                    APAgent.log("Found the file, returning the InputStream");
                    return Files.newInputStream(path);
                } else {
                    APAgent.log("File not found, defaulting");
                    MyFile def = new MyFile(GuiMaster.GUIS_LOC, "colourWheel.png");
                    return def.getInputStream();
                }
            } catch (Exception e) {
                APAgent.log("Null texture file, defaulting");
                MyFile def = new MyFile(GuiMaster.GUIS_LOC, "colourWheel.png");
                return def.getInputStream();
            }

        } else {
            //APAgent.log("    Game texture");
            return file.getInputStream();
        }
    }


    /// Called by Stats.update() to increase the DP based on DP/Min. Used to account for the
    /// bonus dp/min items. Doesn't actually touch the game's internal tracking of the current dp/min
    /// from animals, just intercepts the call to read the current dp/min.
    ///
    /// @return The existing dp/min + dp/min from bonus items, scaled appropriately
    public static int getDpChange(Stats stats){
        int dpIncreaseItems = saveLoaded ? itemManager.getReceivedDpPerMinBonuses() : 0;
        return (int) ((float)(stats.getDpPerMinute() + dpPerMinBonus(dpIncreaseItems)) * 0.18333334F);
    }


    /// Called by Stats.update() to update the displayed dp/min counter to account for the
    /// bonus dp/min items. I don't actually know how the game typically updates this display (I know the
    /// function that does it, but not what calls that function). Since this is purely visual and is called
    /// every tick, it shouldn't cause any issues.
    public static void updateDpPerMinCounter(){
        int dpIncreaseItems = saveLoaded ? itemManager.getReceivedDpPerMinBonuses() : 0;
        EquilinoxGuis.getToolBar().getDppmCounter().setCount(
                GameManager.getSession().getStats().getDpPerMinute() + dpPerMinBonus(dpIncreaseItems)
        );

    }


    /// Replaces the game's fast-forward button with our visually-identical fast-forward toggle button
    /// @param speedUi the ui wrapper that creates the button
    public static void addSpeedToggleButton(SpeedUi speedUi){
        speedUi.addComponent(new SpeedToggleButtonUi(), 0.15F, 0.15F, 0.7F, 0.7F);
    }


    /// Replaces the pop-up mouseover ui for locked shop items to mention base species permits, not linked tasks
    /// @param item the shop item
    /// @return the gui element to display
    public static GuiComponent getLockedShopItemMouseover(ShopItem item){
        if(item.hasLinkedTask()){
            return new LockedRequirementUi("Find in the multiworld", item.getName() + " Permit");
        } else {
            return item.getLockedMouseover();
        }
    }


    /// Called when an entity is removed from the world.
    /// Adds its ID to the list of pending removals, if it could have children.
    /// @param removedEntity the removed entity
    public static void onEntityRemoval(Entity removedEntity){
        String removedEntityType = removedEntity.getBlueprint().getName();

        if(removedEntityType.equalsIgnoreCase("Apple") ||
                removedEntityType.equalsIgnoreCase("Orange") ||
                removedEntityType.equalsIgnoreCase("Coconut") ||
                removedEntityType.equalsIgnoreCase("Mango") ||
                removedEntityType.equalsIgnoreCase("Nut") ||
                removedEntityType.equalsIgnoreCase("Banana")){
            return;
        }

        pendingRemovals.add(removedEntity.getId());
    }


    /// Called when the set of {@link pendingRemovals} hits 500 entity IDs or 1500 game ticks pass, and before saving.
    /// Nulls the parent reference in the {@link InformationComponent} of each living entity whose parent's
    /// ID is in {@link pendingRemovals} to prevent the removed entity from remaining in memory.
    public static void processRemovedEntities(){
        if (pendingRemovals.isEmpty()) {
            return;
        }
        //debug();
        Map<Integer, Entity> entitiesMap = GameManager.getWorld().getEntityGrid().getWorldEntities();

        int cleared = 0;
        for (Entity entity : entitiesMap.values()) {
            InformationComponent info = (InformationComponent) entity.getComponent(ComponentType.INFO);

            if (info != null) {
                Entity parent = info.getParent();
                if (parent != null && pendingRemovals.contains(parent.getId())){
                    info.setParent(null);
                    cleared++;
                }
            }
        }

        APAgent.log("Removed " + cleared + " parent references from " + entitiesMap.size() + " entities, " +
                "after " + pendingRemovals.size() + " species were removed.");

        pendingRemovals.clear();
    }




    // -------------------------------------------------
    // Internal/helper methods for this class or the mod
    // -------------------------------------------------



    /// Handles initialization that can't happen until a save is loaded.
    private static void inGameInit(){

        // Usually, some tasks are locked behind the completion of other tasks. Since
        // tasks can be completed out of order, we need to just unlock all of them right
        // at the start.
        for(Task task : GameManager.getTaskManager().getTasks()){
            if (task.getState() == TaskState.COMPLETE) continue;
            task.unlock();
        }

        //GameManager.getShops().unlockAll(); // Just for testing

        EventManager.EVOLUTION.addListener(APBridge::onEvolution);
        EventManager.POPULATION_ADD.addListener(APBridge::onPopulationAdd);

        //componentAnalysis(); // Debug

        inGameInitialized = true;
        APAgent.log("In-game initialized");
    }


    /// Gets the current version of the AP mod
    public static String getModVersion(){
        return modVersion;
    }


    /// Used by the "Archipelago new world" button to initialize the APClient. Probably should
    /// be renamed.
    /// @param h the room host (eg, "archipelago.gg:62414")
    /// @param s the slot name
    /// @param p the room password
    /// @return true (was going to change to a success indicator, but the way the Client handles threads is unclear to me)
    public static boolean tryConnectAndGen(String h, String s, String p){
        host = h;
        slot = s;
        password = p;
        APAgent.log("Trying to generate a world: host: "+host+", slot: "+slot+", password: "+password.replaceAll(".","*"));
        itemManager = new ItemManager(0, 0, 0);
        locationManager = new LocationManager();
        evolvedSpecies = new ArrayList<>();
        client = APClient.tryConnect(host, slot, password, itemManager, locationManager, true);
        return true;
    }

    /// Called by the toolbar AP menu to connect
    /// @param h host
    /// @param s slot
    /// @param p password
    /// @param im ItemManager
    /// @param lm LocationManager
    public static void newConnection(String h, String s, String p, ItemManager im, LocationManager lm){
        host = h;
        slot = s;
        password = p;
        itemManager = im;
        locationManager = lm;
        APAgent.log("Trying to re/connect in an existing world: host: "+host+", slot: "+slot+", password: "+password.replaceAll(".","*"));
        client = APClient.tryConnect(host, slot, password, itemManager, locationManager, false);
    }


    /// Called by {@link onTaskComplete} to try and send the relevant check.
    public static void trySendTaskCheck(Task task){
        int locId = LocationManager.TaskNameToLocID.get(task.name);
        APAgent.log("Trying to send loc check for task " + task.name + " (id " + locId + ").");
        sendCheck(locId);
    }


    /// Called by  to try and send the relevant check
    public static void trySendEvolutionCheck(String species){
        int locId = LocationManager.SpeciesEvolutionToLocID.get(species);
        APAgent.log("Trying to send loc check for evolving " + species + " (id " + locId + ").");
        sendCheck(locId);
    }


    /// Syncs the internal checked location list with the server's checked location list
    public static void setCheckedLocs(Set<Long> checkedLocs){
        locationManager.setCheckedLocs(checkedLocs);
    }


    /// Tries to send a location check
    ///
    /// @param id the location id to check
    /// @param force try to send the check even if in the local list of checked locations
    /// @return true if the check is successfully sent
    private static boolean sendCheck(int id, boolean force){
        if (!saveLoaded) return false;
        if (!APClient.Connected()){
            APAgent.log("Can't send check while disconnected; queueing (id " + id + ")");
            locationManager.queueLocation(id);
            return false;
        } else if (locationManager.locAlreadyChecked(id) && !force){
            APAgent.log("Previously sent check " + id);
            return true;
        } else if (client.checkLocation(id).getCode() == APResult.ResultCode.SUCCESS){
            APAgent.log("Successfully sent check! (id " + id + ")");
            locationManager.markChecked(id);
            return true;
        } else {
            APAgent.log("Failed to send location check; queueing (id " + id + ")");
            locationManager.queueLocation(id);
            return false;
        }
    }


    /// Tries to send a location check
    /// @param id the location id to check
    /// @return true if the check is successfully sent
    /// @see sendCheck(int id, boolean force)
    private static boolean sendCheck(int id){
        return sendCheck(id, false);
    }


    /// Tries to send all the queued-but-unsent locations
    /// @param force try to send the checks even if in the local list of checked locations
    /// @return true if the queue is successfully emptied (or already empty), false if any check fails to send
    public static boolean tryFlushLocationQueue(boolean force){
        if(!APClient.Connected()){
            APAgent.log("Can't flush the location queue while disconnected!");
            return false;
        }
        while (locationManager.nonemptyQueue()){
            int id = locationManager.popOldestLocation();
            if(!sendCheck(id, force)){
                return false;
            }
            locationManager.markChecked(id);
        }
        return true;
    }


    /// Listens for the Evolution event to send the relevant check
    /// @param data the EventData (contains a `Blueprint` object)
    private static void onEvolution(EventData data){
        Blueprint speciesEvolved = (Blueprint) data.object;
        String speciesName = speciesEvolved.getName();
        APAgent.log("Evolution occurred! Name: " + speciesName);

        evolvedSpecies.add(speciesName);
        trySendEvolutionCheck(speciesName);

        if(SlotData.getGoalCondition() == GoalType.EVOLUTION) {
            if(SlotData.evolvedEnoughSpeciesToGoal(evolvedSpecies)){
                if(tryGoal()){
                    sendNotification(
                            "Goal Complete!",
                            "You've evolved enough of the required species to complete your goal."
                    );
                } else {
                    sendNotification(
                            "Goal Complete; Failed to send",
                            "You've completed your goal condition, we failed to tell the server. Will try again on reconnect."
                    );
                }
            } else {
                if(SlotData.numAlreadyEvolvedSpeciesNeededForGoal(Collections.singletonList(speciesName)) == 1){
                    int needed = SlotData.numNeededSpeciesForEvoGoal();
                    int found = SlotData.numAlreadyEvolvedSpeciesNeededForGoal(evolvedSpecies);
                    sendNotification(speciesName + " counts towards Evolution goal!", "Evolution goal progress: " + found + "/" + needed);
                }
            }
        }

    }


    /// Listens for the Population Add event to send the relevant check
    /// @param data always null
    private static void onPopulationAdd(EventData data){
        Map<Integer, Entity> entitiesMap = GameManager.getWorld().getEntityGrid().getWorldEntities();
        Entity newEntity = entitiesMap.get(Collections.max(entitiesMap.keySet()));

        for(Trait trait : newEntity.getTraits()){
            float value = -100f;
            if (trait instanceof FloatTrait) {
                value = ((FloatTrait) trait).value;
            }
            if(trait.blueprint.getName().equals("Size")){
                processNewSpeciesSize(newEntity.getBlueprint().getName(), value * 10);
            }
        }
    }


    /// Called whenever a new entity spawns to check its size
    private static void processNewSpeciesSize(String species, float size){
        if(!saveLoaded) return;

        if(!(SlotData.includeSize110Checks() || SlotData.includeSize120Checks())) return;
        if(SlotData.getGoalCondition() == GoalType.EVOLUTION && species.equals("Camel") && modVersionAtGeneration < 200) return;

        if (size >= 1.195 && SlotData.includeSize120Checks()){
            int locId = LocationManager.SpeciesAndSizeToSizeLocID.get(species + "1.20");
            if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                APAgent.log("Trying to send 'Size 1.20' check for " + species);
                if (sendCheck(locId)){
                    sendNotification("Size check sent!", "Size 1.20 check for " + species + " sent.");
                }
            }
        }
        if (size >= 1.095 && SlotData.includeSize110Checks()){
            int locId = LocationManager.SpeciesAndSizeToSizeLocID.get(species + "1.10");
            if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                APAgent.log("Trying to send 'Size 1.10' check for " + species);
                if (sendCheck(locId)){
                    sendNotification("Size check sent!", "Size 1.10 check for " + species + " sent.");
                }
            }
        }
    }


    /// Called on a successful connection to an Archipelago server to properly resync
    public static void onConnect(){

        modVersionAtGeneration = SlotData.setCachedOnConnect(client);

        for(Task task : GameManager.getTaskManager().getTasks()){
            if (task.getState() == TaskState.COMPLETE) continue;
            task.unlock();
        }

        if (!tryFlushLocationQueue(false)){
            APAgent.log("Failed to flush the location queue on connection");
        }

        lockShops();
        setCheckedLocs(client.getLocationManager().getCheckedLocations());

        Set<String> union = new HashSet<>(evolvedSpecies);
        union.addAll(locationManager.unlockAlreadyEvolvedSpecies());

        evolvedSpecies = new ArrayList<>(union);

        APAgent.log("Goal condition: " + SlotData.getGoalCondition());

        if (goaled && !serverKnowsWeGoaled){
            APAgent.log("Previously goaled, but did not send. Sending now...");
            tryGoal();
        }

        if(SlotData.getGoalCondition() == GoalType.EVOLUTION){
            APAgent.log("Evolved "
                    + SlotData.numAlreadyEvolvedSpeciesNeededForGoal(evolvedSpecies) + " of the "
                    + SlotData.numNeededSpeciesForEvoGoal() + " needed species to goal (out of " + SlotData.evoGoalSpecies.length +")");
        }

    }

    /// Called by BinaryReaderTransformer to debug save file loading
    public static void printRead(int i){
        APAgent.log("Read an int. Value: " + i);
    }
    public static void printRead(float i){
        APAgent.log("Read a float. Value: " + i);
    }
    public static void printRead(String i){
        APAgent.log("Read a string. Value: " + i);
    }
    public static void printRead(boolean i){
        APAgent.log("Read a bool. Value: " + i);
    }
    public static void printRead(long i){
        APAgent.log("Read a long. Value: " + i);
    }
    public static void printRead(short i){
        APAgent.log("Read a short. Value: " + i);
    }
    public static void printRead(Vector3f i){
        APAgent.log("Read a vector. Value: " + i);
    }


    /// Convert an external image asset into a form the game's GUIs expect
    /// @param name the exact file name (no path)
    /// @return the game's desired Texture object for this kind of thing
    private static Texture initCustomTexture(String name) {
        return Texture.newTexture(new MyFile("res/" + name)).noFiltering().clampEdges().create();
    }


    /// Tries to tell the server that we goaled
    private static boolean tryGoal(){
        if(serverKnowsWeGoaled) return true;
        goaled = true;
        if (client == null) return false;
        if (!client.isConnected()) return false;

        serverKnowsWeGoaled = client.setGameState(ClientStatus.CLIENT_GOAL).getCode() == APResult.ResultCode.SUCCESS;
        return serverKnowsWeGoaled;
    }


    /// Converts a provided version string X.Y.Z to the long XXYYZZ. Used for safer save file loading
    public static long modVersionToLong(String version){
        String[] exps = version.split("\\.");
        return 10000L * Integer.parseInt(exps[0]) + 100L * Integer.parseInt(exps[1]) + Integer.parseInt(exps[2]);
    }


    /// Converts the client mod version to a long using {@link modVersionToLong(String version)}
    public static long modVersionToLong(){
        return modVersionToLong(modVersion);
    }


    /// Used to undo {@link modVersionToLong(String version)}
    public static int[] getVersionFromLong(long number) {
        String numberAsString = String.valueOf(number);
        int major = 0;
        int minor;

        if(numberAsString.length() >= 5){
            major = Integer.parseInt(numberAsString.substring(0, numberAsString.length() - 4));
        }
        if(numberAsString.length() == 3){
            minor = Character.getNumericValue(numberAsString.charAt(0));
        } else {
            minor = Integer.parseInt(numberAsString.substring(numberAsString.length() - 4, numberAsString.length() - 2));
        }
        int bugs = Integer.parseInt(numberAsString.substring(numberAsString.length() - 2));

        return new int[]{major, minor, bugs};
    }


    /// @return the intersection of `evolvedSpecies` with the set of required species for the Evolve Species goal
    public static List<String> getEvolvedSpeciesThatCountTowardsEvoGoal() {
        List<String> speciesList = new ArrayList<>();
        for (String species : evolvedSpecies){
            if (Arrays.asList(SlotData.evoGoalSpecies).contains(species)) speciesList.add(species);
        }
        return speciesList;
    }


    /// Converts the number of Progressive DP/Min Bonus items received into the total bonus to dp/min
    public static int dpPerMinBonus(int bonusItemsReceived){
        int n = bonusItemsReceived;
        return 15 * n * (n + 1);
    }


    /// Finds the highest percent each biome hits across the world
    /// @return a map between the biome (name) and its highest percent in the world
    public static Map<String, Float> getBiomeLevels(){
        APAgent.log("Fetching biome levels");
        Chunk[] chunks = GameManager.getWorld().getChunks();

        Map<String, Float> biomeMaxes = new HashMap<>();

        for (Chunk chunk : chunks){
            Terrain terrain = chunk.getTerrain();
            try{
                Field terrainVerticesField = Terrain.class.getDeclaredField("terrainVertices");
                terrainVerticesField.setAccessible(true);
                TerrainVertex[][] terrainVertices = (TerrainVertex[][]) terrainVerticesField.get(terrain);

                for (TerrainVertex[] vertexVec : terrainVertices) {
                    for (TerrainVertex vertex : vertexVec) {
                        vertex.getBiomeAmounts().forEach((biome, a) ->
                                biomeMaxes.merge(biome.toString(), vertex.getBiomePercent(biome), Math::max)
                        );
                    }
                }

            } catch (Exception e) {
                APAgent.log("Error while getting terrain vertices: " + e.getMessage());
            }
        }

        return biomeMaxes;
    }


    /// Tests the biome percents and sends the relevant check(s)
    public static void processBiomeChecks(){
        getBiomeLevels().forEach((biome, level) -> maxBiomeLevels.merge(biome, level, Math::max));
        for (String biome : maxBiomeLevels.keySet()){
            float value =  maxBiomeLevels.get(biome);

            if (value >= 49.5 && SlotData.includeBiome50Checks()) {
                int locId = LocationManager.BiomeAndValueToBiomeLocID.get(biome + "50");
                if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                    APAgent.log("Trying to send 'Biome 50%' check for " + biome);
                    if (sendCheck(locId)){
                        sendNotification("Biome spread check sent!", "50% check for " + biome + " sent.");
                    }
                }
            }

            if (value >= 89.5 && SlotData.includeBiome90Checks()) {
                int locId = LocationManager.BiomeAndValueToBiomeLocID.get(biome + "90");
                if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                    APAgent.log("Trying to send 'Biome 90%' check for " + biome);
                    if (sendCheck(locId)){
                        sendNotification("Biome spread check sent!", "90% check for " + biome + " sent.");
                    }
                }
            }

            if (value >= 29.5 && SlotData.includeBiome3060Checks()) {
                int locId = LocationManager.BiomeAndValueToBiomeLocID.get(biome + "30");
                if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                    APAgent.log("Trying to send 'Biome 30%' check for " + biome);
                    if (sendCheck(locId)){
                        sendNotification("Biome spread check sent!", "30% check for " + biome + " sent.");
                    }
                }
                if(value >= 59.5){
                    locId = LocationManager.BiomeAndValueToBiomeLocID.get(biome + "60");
                    if(!locationManager.locAlreadyChecked(locId) && !locationManager.locQueued(locId)){
                        APAgent.log("Trying to send 'Biome 60%' check for " + biome);
                        if (sendCheck(locId)){
                            sendNotification("Biome spread check sent!", "60% check for " + biome + " sent.");
                        }
                    }
                }
            }
        }
    }



    // ---------------------------------------------------
    // Methods called by the mod/client to impact the game
    // ---------------------------------------------------


    /// Locks every shop item. Called on load/connect before manually unlocking the correct
    /// shop items. Used to avoid issues with incorrectly locked/unlocked species.
    public static void lockShops(){
        for (ShopItem item : GameManager.getShops().getPlantShop().getShopStock()){
            item.setLocked(true);
        }
        for (ShopItem item : GameManager.getShops().getAnimalShop().getShopStock()){
            item.setLocked(true);
        }
    }

    /// Unlocks a species in-game
    /// @param id the id of the species to unlock
    public static void unlockShopItem(int id){
        GameManager.getShops().unlockItem(id);
    }


    /// Sends the player an in-game notification
    /// @param title the notification title text
    /// @param msg the notification body text
    /// @param warning whether to use the red logo instead of the color logo
    public static void sendNotification(String title, String msg, boolean warning){
        EquilinoxGuis.notify(title, msg, warning ? AP_RED : AP_COLOR, null);
    }

    /// Sends the player an in-game notification with the standard color logo
    public static void sendNotification(String title, String msg){
        sendNotification(title, msg, false);
    }


    /// Increases the player's dp amount
    public static void giveMoney(int amt){
        GameManager.getSession().getStats().increaseDp(amt);
    }

}

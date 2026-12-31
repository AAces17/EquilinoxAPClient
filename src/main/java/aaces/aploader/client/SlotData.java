package aaces.aploader.client;

import aaces.aploader.APAgent;
import aaces.aploader.APBridge;
import utils.BinaryReader;
import utils.BinaryWriter;

import java.util.List;
import java.util.stream.Collectors;

public class SlotData {

    public String ap_world_version;

    public int tasks_reward_dp;
    public int starting_dp;
    public int itempool_dp;
    public int dp_per_min_bonus_count;

    public int goal_selection;
    public String[] evo_goal_species;
    public int evo_goal_count;

    public int free_evolution;

    public int size_checks;
    public int biome_checks;

    public static boolean tasksRewardDP(){
        return tasksRewardDP;
    }

    public static boolean includeSize110Checks() {
        return sizeChecks == 1 || sizeChecks == 2;
    }

    public static boolean includeSize120Checks() {
        return sizeChecks == 1 || sizeChecks == 3;
    }

    public static boolean includeBiomeChecks(){
        return biomeChecks >= 1;
    }

    public static boolean includeBiome50Checks(){
        return biomeChecks == 1 || biomeChecks == 3;
    }

    public static boolean includeBiome3060Checks(){
        return biomeChecks == 4;
    }

    public static boolean includeBiome90Checks(){
        return biomeChecks >= 2;
    }

    public static boolean freeEvolution() {
        return freeEvolution;
    }

    public static GoalType getGoalCondition() {
        switch(goalCondition){
            case 0:
                return GoalType.COMPLETIONIST;
            case 1:
                return GoalType.EVOLUTION;
            default:
                return GoalType.NONE;
        }
    }

    /// Checks whether the provided list of species contains enough of the species in the set of
    /// required species for the Evolve Species goal
    public static boolean evolvedEnoughSpeciesToGoal(List<String> evolvedSpecies){
        return numAlreadyEvolvedSpeciesNeededForGoal(evolvedSpecies) >= numNeededSpeciesForEvoGoal();
    }

    /// Counts how many species from the provided list count towards the Evolve Species goal condition
    /// @param evolvedSpecies the list to check against the list of required species
    /// @return the number of species in `evolvedSpecies` that count towards the goal
    public static int numAlreadyEvolvedSpeciesNeededForGoal(List<String> evolvedSpecies){
        int numberEvolvedFromReqs = 0;

        List<String> lowerCaseList = evolvedSpecies.stream()
                .map(String::toLowerCase)
                .collect(Collectors.toList());

        for(String species : evoGoalSpecies){
            if (lowerCaseList.contains(species.toLowerCase())) {
                numberEvolvedFromReqs++;
            }
        }
        return numberEvolvedFromReqs;
    }

    public static int numNeededSpeciesForEvoGoal(){
        if(evoGoalCount == 0 || evoGoalCount > evoGoalSpecies.length){
            return evoGoalSpecies.length;
        } else {
            return evoGoalCount;
        }
    }

    public static boolean tasksRewardDP, freeEvolution, ignoreOutdatedClient;

    public static int startingDP, itempoolDP, goalCondition, dpPerMinBonusCount, evoGoalCount, sizeChecks, biomeChecks;

    public static String[] evoGoalSpecies;

    public static void saveSlotData(BinaryWriter writer){
        try{
            writer.writeBoolean(tasksRewardDP);
            writer.writeBoolean(freeEvolution);

            writer.writeInt(sizeChecks);
            writer.writeInt(biomeChecks);

            writer.writeInt(startingDP);
            writer.writeInt(itempoolDP);
            writer.writeInt(goalCondition);

            writer.writeInt(dpPerMinBonusCount);

            if (goalCondition == 1){
                writer.writeInt(evoGoalCount);
                writer.writeInt(evoGoalSpecies.length);
                for(String species : evoGoalSpecies){
                    writer.writeString(species);
                }
            }

            writer.writeBoolean(ignoreOutdatedClient);

        } catch (Exception e) {
            APAgent.log("Error saving slot data: ");
            APAgent.log("\t" + e.getMessage());
            e.printStackTrace();
        }
    }

    public static void loadSlotDataFromSave(BinaryReader reader, long versionLastSavedOn){
        try{
            tasksRewardDP = reader.readBoolean();
            freeEvolution = reader.readBoolean();

            if(versionLastSavedOn >= 300){
                sizeChecks = reader.readInt();
                biomeChecks = reader.readInt();
            } else {
                sizeChecks = reader.readBoolean() ? 1 : 0;
                biomeChecks = 0;
            }

            startingDP = reader.readInt();
            itempoolDP = reader.readInt();
            goalCondition = reader.readInt();

            if (versionLastSavedOn >= 200) { // 0.2.0
                dpPerMinBonusCount = reader.readInt();
            } else {
                dpPerMinBonusCount = 0;
            }

            if(goalCondition == 1){
                if(versionLastSavedOn >= 200) { // 0.2.0
                    evoGoalCount = reader.readInt();
                    int goalSpeciesLength = reader.readInt();
                    evoGoalSpecies = new String[goalSpeciesLength];
                    for (int i = 0; i < goalSpeciesLength; i++){
                        evoGoalSpecies[i] = reader.readString();
                    }
                } else {
                    evoGoalCount = 1;
                    evoGoalSpecies = new String[]{"Camel"};
                }
            }

            if (versionLastSavedOn >= 202) { // 0.2.2
                ignoreOutdatedClient = reader.readBoolean();
            } else {
                ignoreOutdatedClient = false;
            }

        } catch (Exception e) {
            APAgent.log("Error loading slot data: ");
            APAgent.log("\t" + e.getMessage());
            e.printStackTrace();
        }
    }

    /// Loads "safe" default settings for use when saved slot data isn't found
    public static void loadDefaults(){
        tasksRewardDP = false;
        freeEvolution = true;
        sizeChecks = 0; // needs to be false to avoid trying to send a check not configured
        biomeChecks = 0;

        startingDP = 5000;
        itempoolDP = 150000;
        goalCondition = 0; // might eventually change to not accidentally miss a goal

        dpPerMinBonusCount = 0;
        evoGoalCount = 1;
        evoGoalSpecies = new String[]{"Camel"};

        ignoreOutdatedClient = false;
    }

    /// Reads the slot data from the server. Technically only needs to happen the very first time we connect,
    /// since the slot data is then saved to the world's save file.
    /// @param client the APClient instance to read slot data from
    /// @return the version of the .apworld used at generation (as a long)
    public static long setCachedOnConnect(APClient client){
        tasksRewardDP = client.slotData.tasks_reward_dp == 1;
        freeEvolution = client.slotData.free_evolution == 1;

        sizeChecks = client.slotData.size_checks;

        startingDP = client.slotData.starting_dp;
        itempoolDP = client.slotData.itempool_dp;
        goalCondition = client.slotData.goal_selection;

        String apworldVersionString = client.slotData.ap_world_version;
        if (apworldVersionString == null) {
            apworldVersionString = "0.1.2";
        }
        long apworldVersion = APBridge.modVersionToLong(apworldVersionString);
        long clientVersion = APBridge.modVersionToLong();

        APAgent.log("Connected to world generated on version " + apworldVersionString + " ("+apworldVersion+")");

        if (apworldVersion > clientVersion && !ignoreOutdatedClient) {
            APAgent.log("Potentially outdated client:");
            APAgent.log("\tClient version: " + APBridge.getModVersion());
            APAgent.log("\tServer version: " + apworldVersionString);

            APBridge.sendNotification(
                    "Outdated Client!",
                    "Server: " + apworldVersionString + " vs Client: " + APBridge.getModVersion(),
                    true
            );

            //TODO: Optionally stop world load? Should be as simple as setting APBridge.saveLoaded = false and quitting
            //Could also add "don't ask again for this world" or something, that shouldn't be hard at all.
            //The hardest part of all that would literally just be the pop up, and stopping the game from running while
            // the pop up is open.
        }

        if (apworldVersion >= 300) {
            biomeChecks = client.slotData.biome_checks;
        } else {
            biomeChecks = 0;
        }

        if (apworldVersion >= 200) {
            dpPerMinBonusCount = client.slotData.dp_per_min_bonus_count;

            evoGoalCount = client.slotData.evo_goal_count;

            APAgent.log("Evo goal count: " + evoGoalCount);

            evoGoalSpecies = client.slotData.evo_goal_species;
        } else {
            dpPerMinBonusCount = 0;
            evoGoalCount = 1;
            evoGoalSpecies = new String[]{"Camel"};
        }

        return apworldVersion;
    }
}
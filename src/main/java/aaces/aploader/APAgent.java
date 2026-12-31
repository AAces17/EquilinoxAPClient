package aaces.aploader;

import aaces.aploader.transformers.*;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;

public class APAgent {

    private static PrintWriter log;

    private static final ClassFileTransformer[] transformers = {
            new MainAppTransformer(),
            new SessionTransformer(),
            new SessionManagerTransformer(),
            new SavesTransformer(),
            new GameManagerTransformer(),
            new MenuPanelGUITransformer(),
            new GameMenuGuiTransformer(),
            new ClaimButtonGuiTransformer(),
            new TaskInfoFrameUiTransformer(),
            new MyKeyboardTransformer(),
            new UnlockGuideUiTransformer(),
            //new BinaryReaderTransformer(), // Used for debugging save file loading
            new EvolveProgressUiTransformer(),
            new EvolveProgressUi2Transformer(),
            new ChildStateSubClassTransformer(),
            new ToolbarTransformer(),
            new TextureManagerTransformer(),
            new StatsTransformer(),
            new SpeedUiTransformer(),
            new ShopItemGuiTransformer(),
            new EntityTransformer()
    };

    public static void premain(
            String args,
            Instrumentation instrumentation) {

        try {
            log = new PrintWriter(
                    new FileWriter("APEqLog.log", false),
                    true
            );

            log.println("[AP] Agent loaded! Mod version " + APBridge.getModVersion());
            log.println("[AP] Java version: "
                    + System.getProperty("java.version"));
            log.println("[AP] Java home: "
                    + System.getProperty("java.home"));

        } catch (IOException e) {
            e.printStackTrace();
            return;
        }

        for(ClassFileTransformer transformer : transformers){
            instrumentation.addTransformer(transformer);
        }

        log("Transformers registered -- EqAP Version " + APBridge.getModVersion());

        long maxHeapMB = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        log("[AP] Max Heap Size: " + maxHeapMB + " MB");
    }

    public static void log(String message) {
        log.println("[AP] " + message);
        System.out.println("[AP] " + message);
    }
}
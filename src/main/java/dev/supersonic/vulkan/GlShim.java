package dev.supersonic.vulkan;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Safety net for the LWJGL gl* methods that GlShimTransformer rewrites (bytecode level).
 *
 * Every wrapped method gets an id from register(). The rewritten method does:
 *   if (GlShim.dead(id)) return <default>;
 *   try { ...original body... } catch (Throwable t) { GlShim.fail(id, t); return <default>; }
 *
 * So one broken GL call is switched off for the rest of the session (and logged once) instead of crashing the game.
 * These methods are called from LWJGL classes, so the class and the three methods must stay public.
 */
public final class GlShim {
    private static final Logger LOG = LoggerFactory.getLogger("SupersonicVulkan");

    /** Ids are written into bytecode with SIPUSH, so they must fit into a short. */
    private static final int MAX_IDS = Short.MAX_VALUE;

    private static final Map<String, Integer> IDS = new HashMap<>();
    private static final List<String> NAMES = new ArrayList<>();
    private static final boolean[] DEAD = new boolean[MAX_IDS];

    private GlShim() {}

    /**
     * @param name e.g. "GL20.glUseProgram"
     * @return the id of this method (the same name always gives the same id), or -1 when the table is full
     */
    public static synchronized int register(String name) {
        Integer known = IDS.get(name);
        if (known != null) return known;
        if (NAMES.size() >= MAX_IDS) return -1;
        int id = NAMES.size();
        NAMES.add(name);
        IDS.put(name, id);
        return id;
    }

    /** @return true when this method failed before and must not run any more (hot path: one array read) */
    public static boolean dead(int id) {
        return id >= 0 && id < MAX_IDS && DEAD[id];
    }

    /** Called from the catch block of a rewritten method. Switches the method off and logs it once. */
    public static void fail(int id, Throwable t) {
        if (t instanceof VirtualMachineError e) throw e;   // OutOfMemoryError, StackOverflowError ...: never hide these
        if (id < 0 || id >= MAX_IDS || DEAD[id]) return;
        DEAD[id] = true;
        String name;
        synchronized (GlShim.class) {
            name = id < NAMES.size() ? NAMES.get(id) : "#" + id;
        }
        LOG.warn("GL call {} failed and is switched off for this session: {}", name, t.toString());
    }
}

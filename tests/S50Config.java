package tests;

import misc.json.Json;
import misc.UVConfig;

/** Resolve settings without starting a simulator. */
public final class S50Config {
    public static void main(String[] args) {
        System.out.println("S50_CONFIG=" + Json.canonical(new UVConfig(args[0]).getEffectiveSettings()));
    }
}

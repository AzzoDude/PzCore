package com.pzcore.agent.hotswap;

/** Hook fixture with two interchangeable implementations for the hot reload test. */
public final class SampleHooks {
    public SampleHooks() {}

    public static String hello() {
        return "HelloWorld";
    }

    public static String helloAgain() {
        return "WhatUp";
    }

    public static int last;

    public static void onStatik(int value) {
        last = value;
    }

    public static void onStatikAgain(int value) {
        last = value * 2;
    }

    public static int instanceCalls;

    public void onEnterInstance(String value) {
        instanceCalls++;
    }
}

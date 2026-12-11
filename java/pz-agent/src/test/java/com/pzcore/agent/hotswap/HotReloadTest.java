package com.pzcore.agent.hotswap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.pzcore.agent.hooks.MethodHook;
import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodHandles;
import java.util.List;
import org.junit.jupiter.api.Test;

class HotReloadTest {
    private static MethodHook hook(String method) {
        return new MethodHook(
                SampleHooks.class.getName().replace('.', '/'),
                method,
                "()Ljava/lang/String;",
                List.of("render"),
                "()",
                "()V",
                false,
                MethodHook.Phase.ENTER);
    }

    @Test
    void dispatcherFollowsRetargetedHandle() throws Exception {
        var messages = new java.util.ArrayList<String>();
        HotReload.enable(messages::add);
        var hook = hook("hello");
        var owner = HotReload.register(hook, getClass().getClassLoader());
        assertNotNull(owner, () -> String.join("\n", messages));
        var dispatcher = Class.forName(
                owner.packageName() + "." + owner.displayName(),
                true,
                getClass().getClassLoader());
        var call = dispatcher.getMethod("call");

        assertEquals("HelloWorld", call.invoke(null));

        HotReload.retarget(hook, MethodHandles.publicLookup().unreflect(SampleHooks.class.getMethod("helloAgain")));

        assertEquals("WhatUp", call.invoke(null));
    }

    @Test
    void sameHookReusesDispatcher() {
        HotReload.enable(message -> {});
        var hook = hook("hello");

        assertSame(
                HotReload.register(hook, getClass().getClassLoader()),
                HotReload.register(hook, getClass().getClassLoader()));
    }

    @Test
    void ownerForUnregisteredHookIsTheHookClass() {
        HotReload.enable(message -> {});

        assertEquals(ClassDesc.of(SampleHooks.class.getName()), HotReload.ownerFor(hook("notRegistered")));
    }
}

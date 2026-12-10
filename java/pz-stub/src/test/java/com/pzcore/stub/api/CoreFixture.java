package com.pzcore.stub.api;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;

public final class CoreFixture {
    private CoreFixture() {}

    public static byte[] coreClass() {
        return ClassFile.of()
                .build(
                        ClassDesc.of("zombie.core.Core"),
                        builder -> builder.withMethodBody(
                                "<clinit>",
                                MethodTypeDesc.of(ConstantDescs.CD_void),
                                AccessFlag.STATIC.mask(),
                                code -> code.new_(ClassDesc.of("zombie.core.GameVersion"))
                                        .dup()
                                        .loadConstant(42)
                                        .loadConstant(23)
                                        .loadConstant(0)
                                        .loadConstant("-RC2")
                                        .invokespecial(
                                                ClassDesc.of("zombie.core.GameVersion"),
                                                "<init>",
                                                MethodTypeDesc.of(
                                                        ConstantDescs.CD_void,
                                                        ConstantDescs.CD_int,
                                                        ConstantDescs.CD_int,
                                                        ConstantDescs.CD_int,
                                                        ConstantDescs.CD_String))
                                        .putstatic(
                                                ClassDesc.of("zombie.core.Core"),
                                                "gameVersion",
                                                ClassDesc.of("zombie.core.GameVersion"))
                                        .loadConstant("a394c913e1")
                                        .putstatic(
                                                ClassDesc.of("zombie.core.Core"),
                                                "gitRevision",
                                                ConstantDescs.CD_String)
                                        .return_()));
    }
}

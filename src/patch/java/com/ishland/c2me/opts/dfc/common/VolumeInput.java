package com.ishland.c2me.opts.dfc.common;

import com.ishland.c2me.opts.dfc.common.ast.AstNode;
import com.ishland.c2me.opts.dfc.common.ast.AstTransformer;
import com.ishland.c2me.opts.dfc.common.gen.jvm.BoundaryBytecodeEmitter;
import com.ishland.c2me.opts.dfc.common.gen.jvm.BytecodeGen;
import com.ishland.c2me.opts.dfc.common.gen.jvm.Value;
import net.minecraft.world.gen.sampler.Sampler;
import org.objectweb.asm.Type;

public final class VolumeInput implements AstNode {
    private static final AstNode[] NONE = {};
    private final Sampler sampler;

    VolumeInput(Sampler sampler) {
        this.sampler = sampler;
    }

    @Override public AstNode[] getChildren() { return NONE; }
    @Override public AstNode transform(AstTransformer transform) { return transform.transform(this); }
    @Override public ReturnType getReturnType() { return ReturnType.F32; }
    @Override public int getVariantAxes() { return VariantAxes.AXIS_ALL; }
    @Override public boolean relaxedEquals(AstNode node) { return node instanceof VolumeInput; }
    @Override public int relaxedHashCode() { return VolumeInput.class.hashCode(); }

    public static final class Emitter implements BoundaryBytecodeEmitter<VolumeInput> {
        @Override public void emitSingle(VolumeInput node, BytecodeGen.Unit unit, Value dst) {
            unit.callSamplerSample(unit.context().newField(Sampler.class, node.sampler));
            dst.store(unit.instructionAdapter(), Type.FLOAT_TYPE);
        }

        @Override public void emitMulti(VolumeInput node, BytecodeGen.Unit unit) {
            unit.callSamplerFill(unit.context().newField(Sampler.class, node.sampler));
        }
    }
}

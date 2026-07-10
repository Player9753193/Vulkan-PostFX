package com.ionhex975.vulkanpostfx.client.params;

import com.ionhex975.vulkanpostfx.client.pack.ActiveShaderPackManager;
import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.Map;

public final class VpfxParameterUniformBuffer {
    public static final String BLOCK_NAME = "VpfxParams";
    public static final int PARAMETER_SLOT_COUNT = VpfxPackParameterStore.PARAMETER_SLOT_COUNT;

    public static final int UBO_SIZE;

    static {
        Std140SizeCalculator calculator = new Std140SizeCalculator();
        for (int i = 0; i < PARAMETER_SLOT_COUNT; i++) {
            calculator.putVec4();
        }
        UBO_SIZE = calculator.get();
    }

    private static GpuBuffer nativeUniformBuffer;
    private static GpuBufferSlice nativeUniformSlice;

    private VpfxParameterUniformBuffer() {
    }

    public static GpuBufferSlice writeAndGetNativeSlice() {
        RenderSystem.assertOnRenderThread();
        ensureNativeUniformAllocated();
        writeToExisting(nativeUniformBuffer);
        return nativeUniformSlice;
    }

    public static void writeToExisting(GpuBuffer buffer) {
        if (buffer == null || buffer.isClosed()) {
            return;
        }
        RenderSystem.assertOnRenderThread();

        ShaderPackContainer activePack = ActiveShaderPackManager.getActivePack();
        VpfxPackManifest manifest = activePack != null && activePack.isVpfxNativePack() && activePack.vpfxDefinition() != null
                ? activePack.vpfxDefinition().getManifest()
                : null;
        Map<String, float[]> values = VpfxPackParameterStore.effectiveValues(manifest);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            Std140Builder builder = Std140Builder.onStack(stack, UBO_SIZE);
            for (int slot = 0; slot < PARAMETER_SLOT_COUNT; slot++) {
                float x = 0.0F;
                float y = 0.0F;
                float z = 0.0F;
                float w = 0.0F;
                if (manifest != null) {
                    for (VpfxPackParameterDefinition definition : manifest.getParameters().values()) {
                        if (definition.slot() == slot) {
                            float[] value = values.get(definition.id());
                            if (value == null) {
                                value = definition.defaultVec4();
                            }
                            float[] clamped = definition.clamp(value);
                            x = clamped[0];
                            y = clamped[1];
                            z = clamped[2];
                            w = clamped[3];
                            break;
                        }
                    }
                }
                builder.putVec4(x, y, z, w);
            }
            ByteBuffer data = builder.get();
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), data);
        }
    }

    private static void ensureNativeUniformAllocated() {
        if (nativeUniformBuffer != null && !nativeUniformBuffer.isClosed() && nativeUniformSlice != null) {
            return;
        }
        nativeUniformBuffer = RenderSystem.getDevice().createBuffer(
                () -> "VulkanPostFX Native VpfxParams UBO",
                136,
                UBO_SIZE
        );
        nativeUniformSlice = nativeUniformBuffer.slice(0L, UBO_SIZE);
    }
}

package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Backend-neutral runtime pass node produced from a validated VPFX graph.
 */
public final class VpfxRuntimePassNode {
    private final int sourceIndex;
    private final String passId;
    private final String debugLabel;
    private final String vertexShader;
    private final String fragmentShader;
    private final List<VpfxPassInput> inputs;
    private final List<String> inputTargets;
    private final List<String> inputTextures;
    private final String outputTarget;
    private final Map<String, VpfxUniformBinding> uniformBindings;

    public VpfxRuntimePassNode(
            int sourceIndex,
            String passId,
            String debugLabel,
            String vertexShader,
            String fragmentShader,
            List<String> inputTargets,
            List<String> inputTextures,
            String outputTarget,
            Map<String, VpfxUniformBinding> uniformBindings
    ) {
        this(
                sourceIndex,
                passId,
                debugLabel,
                vertexShader,
                fragmentShader,
                List.of(),
                inputTargets,
                inputTextures,
                outputTarget,
                uniformBindings
        );
    }

    public VpfxRuntimePassNode(
            int sourceIndex,
            String passId,
            String debugLabel,
            String vertexShader,
            String fragmentShader,
            List<VpfxPassInput> inputs,
            List<String> inputTargets,
            List<String> inputTextures,
            String outputTarget,
            Map<String, VpfxUniformBinding> uniformBindings
    ) {
        this.sourceIndex = sourceIndex;
        this.passId = passId;
        this.debugLabel = debugLabel == null ? "" : debugLabel;
        this.vertexShader = vertexShader;
        this.fragmentShader = fragmentShader;
        this.inputs = Collections.unmodifiableList(new ArrayList<>(inputs == null ? List.of() : inputs));
        this.inputTargets = Collections.unmodifiableList(new ArrayList<>(inputTargets));
        this.inputTextures = Collections.unmodifiableList(new ArrayList<>(inputTextures));
        this.outputTarget = outputTarget;
        this.uniformBindings = Collections.unmodifiableMap(new LinkedHashMap<>(uniformBindings));
    }

    public int sourceIndex() {
        return sourceIndex;
    }

    public String passId() {
        return passId;
    }

    public String debugLabel() {
        return debugLabel;
    }

    public String vertexShader() {
        return vertexShader;
    }

    public String fragmentShader() {
        return fragmentShader;
    }

    /**
     * Original validated input declarations.
     *
     * Backends should prefer this list over reconstructing inputs from inputTargets/inputTextures,
     * because it preserves sampler names and use_depth_buffer flags. The split target/texture lists
     * remain for diagnostics and older callers.
     */
    public List<VpfxPassInput> inputs() {
        return inputs;
    }

    public List<String> inputTargets() {
        return inputTargets;
    }

    public List<String> inputTextures() {
        return inputTextures;
    }

    public String outputTarget() {
        return outputTarget;
    }

    public Map<String, VpfxUniformBinding> uniformBindings() {
        return uniformBindings;
    }

    public boolean writesMain() {
        return "minecraft:main".equals(outputTarget);
    }

    @Override
    public String toString() {
        return "RuntimePass{" + passId
                + ", index=" + sourceIndex
                + ", inputs=" + inputTargets
                + ", textures=" + inputTextures
                + ", output='" + outputTarget + '\''
                + ", uniforms=" + uniformBindings.values()
                + '}';
    }
}

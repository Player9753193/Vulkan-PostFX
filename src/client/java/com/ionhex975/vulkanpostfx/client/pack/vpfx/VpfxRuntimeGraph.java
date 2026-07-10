package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Backend-neutral, validated runtime graph.
 *
 * This is the stable hand-off object between pack parsing/validation and concrete
 * backends such as Minecraft PostChain or future native/Vulkan execution.
 */
public final class VpfxRuntimeGraph {
    private final String packId;
    private final String entryPostEffect;
    private final Map<String, VpfxTargetDefinition> targets;
    private final Map<String, VpfxPackParameterDefinition> parameters;
    private final List<VpfxRuntimePassNode> passes;
    private final List<String> executionOrder;
    private final Map<String, String> targetProducers;
    private final Map<String, Map<String, VpfxUniformBinding>> passUniformBindings;

    public VpfxRuntimeGraph(
            String packId,
            String entryPostEffect,
            Map<String, VpfxTargetDefinition> targets,
            Map<String, VpfxPackParameterDefinition> parameters,
            List<VpfxRuntimePassNode> passes,
            List<String> executionOrder,
            Map<String, String> targetProducers,
            Map<String, Map<String, VpfxUniformBinding>> passUniformBindings
    ) {
        this.packId = packId;
        this.entryPostEffect = entryPostEffect;
        this.targets = Collections.unmodifiableMap(new LinkedHashMap<>(targets));
        this.parameters = Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        this.passes = Collections.unmodifiableList(new ArrayList<>(passes));
        this.executionOrder = Collections.unmodifiableList(new ArrayList<>(executionOrder));
        this.targetProducers = Collections.unmodifiableMap(new LinkedHashMap<>(targetProducers));

        Map<String, Map<String, VpfxUniformBinding>> uniformCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, VpfxUniformBinding>> entry : passUniformBindings.entrySet()) {
            uniformCopy.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
        }
        this.passUniformBindings = Collections.unmodifiableMap(uniformCopy);
    }

    public String packId() {
        return packId;
    }

    public String entryPostEffect() {
        return entryPostEffect;
    }

    public Map<String, VpfxTargetDefinition> targets() {
        return targets;
    }

    public Map<String, VpfxPackParameterDefinition> parameters() {
        return parameters;
    }

    public List<VpfxRuntimePassNode> passes() {
        return passes;
    }

    public List<String> executionOrder() {
        return executionOrder;
    }

    public Map<String, String> targetProducers() {
        return targetProducers;
    }

    public Map<String, Map<String, VpfxUniformBinding>> passUniformBindings() {
        return passUniformBindings;
    }

    public int passCount() {
        return passes.size();
    }

    public int targetCount() {
        return targets.size();
    }

    public int parameterCount() {
        return parameters.size();
    }

    public boolean hasUniformBindings() {
        return !passUniformBindings.isEmpty();
    }

    public String describe() {
        return "RuntimeGraph{pack='" + packId + '\''
                + ", entry='" + entryPostEffect + '\''
                + ", passes=" + passCount()
                + ", targets=" + targetCount()
                + ", parameters=" + parameterCount()
                + ", order=" + executionOrder
                + '}';
    }

    @Override
    public String toString() {
        return describe();
    }
}

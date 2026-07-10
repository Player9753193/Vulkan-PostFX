package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Non-throwing result object for VPFX pack discovery/loading.
 *
 * tryLoad(Path) is kept for old callers, but new UI/diagnostic code should use
 * loadDetailed(Path) so a bad pack can be shown as an actionable error instead
 * of bubbling up as an opaque exception.
 */
public final class VpfxPackLoadResult {
    public enum Status {
        SUCCESS,
        NOT_VPFX,
        FAILURE
    }

    private final Status status;
    private final Path sourcePath;
    private final VpfxNativePackDefinition definition;
    private final VpfxPackFailureStage failureStage;
    private final String code;
    private final String path;
    private final String message;

    private VpfxPackLoadResult(
            Status status,
            Path sourcePath,
            VpfxNativePackDefinition definition,
            VpfxPackFailureStage failureStage,
            String code,
            String path,
            String message
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.sourcePath = sourcePath;
        this.definition = definition;
        this.failureStage = failureStage == null ? VpfxPackFailureStage.NONE : failureStage;
        this.code = code == null ? "" : code;
        this.path = path == null ? "" : path;
        this.message = message == null ? "" : message;
    }

    public static VpfxPackLoadResult success(Path sourcePath, VpfxNativePackDefinition definition) {
        return new VpfxPackLoadResult(
                Status.SUCCESS,
                sourcePath,
                definition,
                VpfxPackFailureStage.NONE,
                "OK",
                "-",
                "Loaded successfully"
        );
    }

    public static VpfxPackLoadResult notVpfx(Path sourcePath) {
        return new VpfxPackLoadResult(
                Status.NOT_VPFX,
                sourcePath,
                null,
                VpfxPackFailureStage.PACK_DISCOVERY,
                "NOT_VPFX",
                "pack.json",
                "Missing pack.json, not recognized as VPFX native pack"
        );
    }

    public static VpfxPackLoadResult failure(
            Path sourcePath,
            VpfxPackFailureStage failureStage,
            String code,
            String path,
            String message
    ) {
        return new VpfxPackLoadResult(
                Status.FAILURE,
                sourcePath,
                null,
                failureStage,
                code,
                path,
                message
        );
    }

    public Status status() {
        return status;
    }

    public Path sourcePath() {
        return sourcePath;
    }

    public VpfxNativePackDefinition definition() {
        return definition;
    }

    public VpfxPackFailureStage failureStage() {
        return failureStage;
    }

    public String code() {
        return code;
    }

    public String path() {
        return path;
    }

    public String message() {
        return message;
    }

    public boolean loaded() {
        return status == Status.SUCCESS && definition != null;
    }

    public boolean notVpfx() {
        return status == Status.NOT_VPFX;
    }

    public boolean failed() {
        return status == Status.FAILURE;
    }

    public VpfxPackLoadException toException() {
        return new VpfxPackLoadException(code, path, "[" + failureStage + "] " + message);
    }

    public String describe() {
        return "VpfxPackLoadResult{" + status
                + ", stage=" + failureStage
                + ", code='" + code + '\''
                + ", path='" + path + '\''
                + ", message='" + message + '\''
                + '}';
    }

    @Override
    public String toString() {
        return describe();
    }
}

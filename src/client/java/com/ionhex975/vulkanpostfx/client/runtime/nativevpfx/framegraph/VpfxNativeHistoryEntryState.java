package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

/**
 * Pure state machine for a persistent/history/ping-pong native target entry.
 *
 * historyValid semantics (NR-3.1):
 * - false right after creation, resize, format change, or release — the previous-frame
 *   content is not real history yet (the textures are deterministically cleared, so
 *   sampling is defined, but shaders see black instead of stale garbage);
 * - true only after a complete native frame succeeded and {@link #commitSuccessfulFrame()}
 *   ran. Failed frames never call commit, so history never advances on failure.
 *
 * ping_pong note: double buffering here is CROSS-FRAME only. history:<id> always samples
 * the previous frame's buffer; there is no same-frame multi-pass rotation.
 */
public final class VpfxNativeHistoryEntryState {
    private final boolean doubleBuffered;
    private int writeIndex;
    private boolean historyValid;

    public VpfxNativeHistoryEntryState(boolean doubleBuffered) {
        this.doubleBuffered = doubleBuffered;
    }

    public boolean doubleBuffered() {
        return doubleBuffered;
    }

    public int writeIndex() {
        return writeIndex;
    }

    public int readIndex() {
        return doubleBuffered ? 1 - writeIndex : writeIndex;
    }

    public boolean historyValid() {
        return historyValid;
    }

    /** Called only after the whole native frame executed successfully. */
    public void commitSuccessfulFrame() {
        if (doubleBuffered) {
            writeIndex = 1 - writeIndex;
        }
        historyValid = true;
    }

    /** Called on recreation/release; history content must not be trusted afterwards. */
    public void invalidate() {
        historyValid = false;
        writeIndex = 0;
    }
}

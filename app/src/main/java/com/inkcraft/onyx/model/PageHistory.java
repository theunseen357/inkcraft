package com.inkcraft.onyx.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Atomic, bounded snapshot Undo/Redo stack for shapes on a page.
 * Generic so it is 100% unit-testable on the JVM without Android dependencies.
 */
public final class PageHistory<T> {
    private static final int DEFAULT_MAX_DEPTH = 60;

    private final int maxDepth;
    private final Deque<List<T>> undoStack = new ArrayDeque<>();
    private final Deque<List<T>> redoStack = new ArrayDeque<>();

    public PageHistory() {
        this(DEFAULT_MAX_DEPTH);
    }

    public PageHistory(int maxDepth) {
        this.maxDepth = Math.max(1, maxDepth);
    }

    public synchronized void clear() {
        undoStack.clear();
        redoStack.clear();
    }

    /**
     * Record the state right BEFORE an atomic mutation (stroke add, erase gesture, clear page).
     */
    public synchronized void recordBeforeState(List<T> previousState) {
        undoStack.addLast(new ArrayList<>(previousState));
        while (undoStack.size() > maxDepth) {
            undoStack.removeFirst();
        }
        redoStack.clear();
    }

    public synchronized boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public synchronized int undoDepth() {
        return undoStack.size();
    }

    public synchronized int redoDepth() {
        return redoStack.size();
    }

    /**
     * Pops the previous state from undoStack, pushes currentState onto redoStack,
     * and returns the state to restore (or null if nothing to undo).
     */
    public synchronized List<T> undo(List<T> currentState) {
        if (undoStack.isEmpty()) {
            return null;
        }
        redoStack.addLast(new ArrayList<>(currentState));
        return new ArrayList<>(undoStack.removeLast());
    }

    /**
     * Pops the next state from redoStack, pushes currentState onto undoStack,
     * and returns the state to restore (or null if nothing to redo).
     */
    public synchronized List<T> redo(List<T> currentState) {
        if (redoStack.isEmpty()) {
            return null;
        }
        undoStack.addLast(new ArrayList<>(currentState));
        return new ArrayList<>(redoStack.removeLast());
    }
}

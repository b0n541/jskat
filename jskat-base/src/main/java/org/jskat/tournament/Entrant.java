package org.jskat.tournament;

import org.jskat.player.JSkatPlayer;

import java.util.function.Supplier;

/** Each factory invocation must create a fresh player for one seat. */
public record Entrant(EntrantIdentity identity, String displayName, Supplier<JSkatPlayer> factory) {}

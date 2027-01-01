package org.jskat.tournament;

/** One-based deal and seating, zero-based indices in saved entrant order. */
public record GameId(int deal, int first, int second, int seating) {}

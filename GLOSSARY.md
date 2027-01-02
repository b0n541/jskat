# JSkat

JSkat supports playing Skat and comparing the strength of AI players.

## Language

**AI tournament**:
A finite set of Skat games comparing two or more AI entrants. A paused tournament remains the same tournament when resumed.

**Entrant**:
A specific version and fixed configuration of an AI competing for one rating in a tournament. Different versions or configurations of the same AI can be separate entrants.

**Comparison**:
Six games between two entrants on the same deal, one for each seating in which both entrants appear. Each entrant plays each hand three times.

**Scheduled game**:
One seating of a comparison, identified within a tournament by its deal number, entrant pair and seating number. A retry is another attempt at the same scheduled game.

**Completed tournament game**:
A scheduled game with a saved result. A passed-in game counts as completed once its outcome is saved.

**Comparison result**:
The win, draw or loss used to rate a completed comparison. Each entrant totals the tournament points from its nine seat appearances. The higher total wins and equal totals draw.

**Passed-in game**:
A game in which all three players pass. It has no declarer and a game value of zero.

**Tournament Elo rating**:
An estimate of an entrant’s relative strength within one tournament. All entrants start on equal terms in each new tournament.

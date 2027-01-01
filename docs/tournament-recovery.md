# Tournament reopen measurement for #265

Two fresh JVMs reopened the same completed tournament on Linux x86-64
(kernel 7.0.0-114048-tuxedo, Intel Core Ultra 9 275HX, Temurin 25+36,
`-Xmx256m`). Both files were on tmpfs. The times measure parsing, validation
and rating with memory-backed storage. Physical disk reads, game execution
and the cost of forcing each append are outside this measurement.

| Run | Open time | Peak process RSS |
| --- | ---: | ---: |
| 1 | 6.858 s | 362,276 KiB |
| 2 | 6.746 s | 366,400 KiB |

To reproduce, use the standard catalog without models (Random and Algorithm).
Call `pause()` before `start` with 1,666,666 shuffled deals and one worker to
write the metadata without dispatch. Fill results.jsonl in deal order with
six LF-terminated records per deal, varying seating from 1 through 6.

```json
{"id":{"deal":1,"first":0,"second":1,"seating":1},"declarer":0,"value":18}
```

In each new process, construct the coordinator and use `System.nanoTime()`
around `open(folder)`. Read VmHWM from /proc/self/status after Open. Both
runs returned 9,999,996 saved games and 1,666,666 rated comparisons with
no problems. The process peak includes JVM overhead beyond the Java heap.

The metadata occupied 397,222,401 bytes (238 bytes per deal) and results
occupied 803,333,052 bytes (80 bytes per game). The initial estimates of
512 and 256 bytes respectively provide headroom for this workload.

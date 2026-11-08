# From intent to materialization

The history of engineering is a series of steps removed between a decision and its result, each one automated and then
checked. Flows is one more such step, for hardware.

Flows automates one transformation: from sequential code, as a designer thinks about it, to the next-state logic
hardware requires. Done by hand, that transformation is repeated in every design, with fresh chances for bugs each time.
Done by a compiler, it's written and tested once.

## The arc of automation

1. The craftsman. Intent and making happen in one person, with no hops and no scale.
2. Division of labor (Adam Smith's pin factory, 1776). It scales, but every hop is a person, so you get the telephone game.
3. Encoded intent (the Jacquard loom, 1804). The pattern goes on punched cards and the machine weaves it. It's the first
   time intent is stored separately from execution, and it directly inspired Babbage.
4. Programmable machines (numerical control at MIT, 1952, then CAD/CAM). Intent becomes geometry and the machine cuts it.
5. Compilers (FORTRAN, 1957). Intent becomes formulas, and translation to machine code is automated. Backus was told it
   couldn't match hand-written assembly, the same objection HLS hears today.
6. Hardware catches up. Hand-drawn chip layouts, then the Mead–Conway design rules (1979–80), logic synthesis (Synopsys,
   1986), and automated place-and-route. Each one moved designers up one level of abstraction.
7. Now: natural language. LLMs turn stated intent straight into code, and increasingly into hardware.

Each automated hop created the need to check its result: debuggers followed compilers, timing analysis followed
synthesis. The forward step comes first and the backward step follows.

## Where it leads

The arc of automation leads to working on the problem at an ever-higher level. The visible horizon now is co-design of
the hardware and the computations it runs - each side informs the next generation of the other. Today the sharpest
version of this problem is AI: it's now among the largest consumers of computation, its workloads change faster than
chips can be redesigned, and the cost of every result is measured directly, in energy and money per token. Insights from
AI models lead to better-balanced chips (memory vs computing power) and current hardware bottlenecks often lead to
smarter structure of computation (e.g. grouped-query attention, FlashAttention). The further exploration on the
computation side is figuring out which costs contribute to quality of the result the most. On the hardware side, the
further exploration is what is the most efficient way to structure the physical substrate (e.g. [Mark Horowitz's Computing's Energy Problem (and what we can do about it)](https://ieeexplore.ieee.org/document/6757323)).
Ultimately the problem that engineers are solving is figuring out how to leverage laws of physics to get most quality of
results in the most efficient way.

The long-term vision is automating the search space of the substrate structure itself - experimenting with number of
ALUs, interconnects, amounts of scratchpad memory near ALUs, connecting the physical aspects (heat, voltage droops,
sustainable throughput) to quality of output so that a change anywhere, in the model or in the silicon, shows its effect
on both quality and physics.

## Principles

### Intent versus implementation

How work is distributed over clock cycles is essential complexity, and Flows keeps it firmly in your hands: you place
every step. The boilerplate around an FSM (state enum, case statement, next-state logic) is accidental complexity, and
the compiler generates it. In compiler terms, it transforms the time perspective (what happens, in what order) into the
state perspective (what each register holds on the next clock edge).

### Software's division of labor, applied to hardware

The core ideas of Flows are not new theory. They are engineering principles that software settled decades ago, applied to
hardware: use abstractions where they buy development speed, and spend optimization effort only where performance is
critical. Knuth put it precisely in the full version of a quote that is usually cut short:

> We should forget about small efficiencies, say about 97% of the time: premature optimization is the root of all evil.
> Yet we should not pass up our opportunities in that critical 3%.

Software made this split workable with two kinds of tools. High-level languages handle the 97%: the programmer states
intent, and the compiler takes care of the mechanical translation. Profilers find the 3%, in terms of the programmer's own
source, so optimization effort goes where it pays.

Hardware has had only a weak version of the first and none of the second. RTL makes the designer write the mechanical
translation by hand everywhere (state encodings, next-state logic, handshakes), whether or not that part of the design is
critical. And when a design fails timing, the report names generated registers, not the decision that caused the problem.

Flows provides both halves:
* For the 97%: sequential code with explicit cycles. The compiler transforms the time perspective into the state
  perspective, and the designer keeps the essential decision of how work is distributed over cycles.
* For the 3%: mapping timing failures back to source, which works as a profiler for hardware. It points at the step that
  does too much, and the fix stays at the level of intent: move a `step`, or write that one spot closer to the
  wire-and-register end of the language.

The result is the same lowest-hanging-fruit approach software takes for granted: refine only where it pays, and keep
everything else at the level where it is fastest to write, read and change.

### The trade-off dials

* Centralize vs replicate. A register written by many steps becomes a routing hub; splitting it into per-step copies
  trades area for shorter routes.
* Time vs space. A `step` gives each part of the work its own circuit, evaluated every cycle, with step bits choosing which
  result counts (two multipliers side by side instead of one chained pair).
* Where the merge happens: at the write (one register, a selection in front of it) or at the read (several copies, a
  selection after them).
* Memory-bound vs compute-bound.

Timing failures expose the physical limit, and the fix belongs in your decisions.

## The current roadmap: scaling sophistication in hardware

The limit on hardware autonomy is how much control logic people can write correctly. Flows raises it, using KV-cache
paging in hardware as an example.

Once the bookkeeping logic of accumulating state and carrying it over cycle boundaries is automated, more sophisticated
data structures (lists, arrays, binary trees) become available to scale the autonomy of hardware. For a lot of logic in
hardware, the development cycle speed and correctness are more important than squeezing every last LUT out of design.
Flows aims to turn hardware development into a spectrum - from quick prototyping using macros to optimizing resource
usage by driving the ports directly. It aims to provide a single programming model all the way from simulation to ASIC
while keeping the designs correct by construction.

## Origins

Several episodes showed connected patterns that inspired Flows:

* Dagger Producers framework requires developers to split asynchronous multi-step queries into non-blocking bits and
  connect them using types. This works reasonably well for simple linear control flow but becomes rather awkward in case
  of loops with data-driven conditions because it requires explicit unrolling of the loop structure (restarting the loop
  body after iteration and entering the loop). The very same problem arises in hardware because SystemVerilog describes
  one step of evolution, requiring essentially manual implementation of phi function (data is taken from different places
  based on whether loop is just starting or repeating iteration). Compilers hide it in software so the same can be done
  in hardware.
* Finite state machines appear near-universally in SystemVerilog code. Writing them manually (and adjusting them when
  the protocol changes) adds no value.
* `always_comb` already lets you assign a variable several times and accumulates the result within a cycle; Flows extends
  the same idea across cycle boundaries

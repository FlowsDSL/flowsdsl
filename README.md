# Flows

Flows aims to turn the hardware learning curve from a wall into a gentle slope, and to make iteration faster, without
hiding the hardware. You write sequential code, every `step` is a clock edge you placed, and the compiler builds the state
machine.

* **Explicit:** you decide where every clock cycle ends. Closer to Bluespec than to HLS ([comparison](#related-approaches)).
* **Observable:** cycle-by-cycle traces from the running card, mapped back to your source.
* **Fast to iterate:** when Vivado reports a timing failure, the editor shows which step and which variables caused it
  ([how](documentation/mappingTimingFailures/MappingTimingFailures.md)).
* **Checked:** handshakes with backpressure, plus connection and driver checks at compile time.

All traces in this documentation were captured on an Alveo U50, not in simulation. The ping responder below runs on the FPGA
card and answers real ping requests from another computer, keeping up with 10 Gigabit Ethernet at full speed and
starting each reply before the request has finished arriving. [This page](documentation/CompletePath.md) shows how to run the
`PingResponder` example on FPGA and includes the complete trace.

## What it's for

* **Learning hardware:** learn to think in hardware as you go. Start with simple designs that are still correct by construction,
  see in the trace what the hardware did in every cycle, and learn more hardware concepts as they're needed rather than upfront.
* **RTL engineers:** write control-heavy logic (protocol handling, queues, data movement) without hand-writing the FSM, and check
  the result yourself: the [compiler page](documentation/Compiler.md) shows how source maps to readable SystemVerilog, and the
  [platform page](documentation/Platform.md) compares resource usage with vendor IP.
* **Hardware teams:** change cycle timing with small source diffs instead of FSM rewrites, catch connection and handshake
  mistakes at compile time, and give everyone the same source-level view of what the hardware did.

## How it works

Flows is a language with familiar control flow (loops, branches, early exits) and [explicit clock cycles](#how-is-this-different-from-software).
You decide what happens in each step, and the compiler works out the hardware details that follow:
* a transform is ordinary sequential code; the `step` keyword marks where one step ends and the next begins
* within a step, you can assign a variable several times, just like in software ([see how](documentation/Compiler.md))
* transforms run in parallel and are connected in a `system` block. A `wire with backpressure` makes the sender wait when
  the receiver isn't ready, and a queue is an ordinary instance placed on such a connection to buffer between them.
* the hardware streams every transform's state to the host, so you debug against your source (line numbers, transforms, variables),
  step by step, on the board. Tracing is part of the hardware program from the first build, so when something unexpected happens
  the trace is already there

The ping responder below demonstrates the approach. It is compiled to a hardware flash image (known as bitfile) in a single build step.

## From source to bitfile

The Flows compiler translates source code into SystemVerilog (low-level hardware description language). Vivado (AMD's
FPGA toolchain) then builds that into a hardware flash image. Hand-written SystemVerilog plumbing connects the compiled
code to the card's PCIe and Ethernet port. The FPGA's built-in serial link turns the signal on the wire into raw bits,
and the plumbing turns those bits into packets and back. [Platform underneath](documentation/Platform.md) page explains this design
choice.

SystemVerilog generated from ping responder source code below meets timing (meaning Vivado lays out FPGA cells in a way
that propagates the signal in time for logic to work reliably) at 322 MHz required to keep up with 10 Gigabit Ethernet
(322.265625 * 32 = 10312.5; 10312.5 * 64 / 66 = 10000 - see [Ethernet under the hood](documentation/Ethernet.md) page for details of where 64
and 66 come from).

## Ping example

```
  1  // SPDX-License-Identifier: Apache-2.0
  2  // Copyright 2026 Flows author <flows.dsl@proton.me>
  3  
  4  /* Combined headers to read at once rather than one by one */
  5  struct EthernetIPAndICMP {
  6      Ethernet: EthernetHeader;
  7      IP: IPHeader;
  8      ICMP: ICMPHeader;
  9  }
 10  
 11  /* Essential fields from incoming packets that are sent from receiver transform to sender transform */
 12  struct ResponderHeader {
 13      EthernetSource: EthernetAddress;
 14      EthernetDestination: EthernetAddress;
 15      IPSource: IPAddress;
 16      IPDestination: IPAddress;
 17      IPTotalLength: Bit[16];
 18      ICMPChecksum: Bit[16];
 19  }
 20  
 21  oneof BlankOrResponderHeader { Blank, ResponderHeader }
 22  
 23  /* Fragment of incoming packet body (data following Ethernet/IP/ICMP headers) */
 24  struct BodyWord {
 25      Data: Bit[64];
 26      ByteCount: Bit[4];
 27      Last: Bit;
 28  }
 29  
 30  oneof BlankOrBodyWord { Blank, BodyWord }
 31  
 32  /* This block describes a stateful transform that runs continuously, taking inputs, accumulating the state over time and producing outputs.
 33   * At fixed time intervals, "Network" input bus provides next word that has next 4 bytes (+ flag indicating end of the packet).
 34   */
 35  transform PingResponderReceiver (Network: Network32Word, HeaderQueue: BlankOrResponderHeader, BodyQueue: BlankOrBodyWord) {
 36      while (true) {
 37          EthernetIPAndICMP Headers = EthernetIPAndICMP{};
 38          Bit HeadersAreComplete = 0;
 39          /* Construct incoming network packet headers from incoming 4-byte words */
 40          ReadFixedLength(where: Network, what: Headers, complete: HeadersAreComplete);
 41          /* If packet is shorter than required minimum headers, skip it */
 42          if (!HeadersAreComplete) {
 43              continue;
 44          }
 45          /* Check that it's ICMP echo request packet. We still need to read the entire packet but the question
 46           * is whether we send a response */
 47          Bit Copy = Headers.Ethernet.EtherType == ETHERTYPE_IP && Headers.IP.Version == 4 && Headers.IP.HeaderLength == 5 &&
 48              Headers.IP.Protocol == IP_PROTOCOL_ICMP && Headers.IP.TotalLength >= 24 && Headers.ICMP.Type == ICMP_ECHO_REQUEST;
 49          if (Copy) {
 50              AssertingPush(where: HeaderQueue, what: ResponderHeader{
 51                  EthernetSource: Headers.Ethernet.Destination, EthernetDestination: Headers.Ethernet.Source,
 52                  IPSource: Headers.IP.Destination, IPDestination: Headers.IP.Source,
 53                  IPTotalLength: Headers.IP.TotalLength, ICMPChecksum: Headers.ICMP.ICMPChecksum });
 54          }
 55          /* Read rest of the packet and copy it to body queue if it's ICMP echo request packet */
 56          BodyWord DataWord = BodyWord{};
 57          while (true) {
 58              ReadVariableLength(where: Network, what: DataWord);
 59              if (Copy) {
 60                  AssertingPush(where: BodyQueue, what: DataWord);
 61              }
 62              if (DataWord.Last) {
 63                  break;
 64              }
 65          }
 66          step;
 67      }
 68  }
 69  
 70  /* This transform is responsible for driving the network port sender interface. For each request enqueued by Receiver
 71   * transform, writes an echo reply: header with swapped addresses and adjusted checksums, then the original body
 72   */
 73  transform PingResponderSender (Network: Network32Word, HeaderQueue: BlankOrResponderHeader, BodyQueue: BlankOrBodyWord) {
 74      while (true) {
 75          /* Check if there's entry in header queue */
 76          if (HeaderQueueWord is ResponderHeader) {
 77              /* If there is, copy it to local variable and pop it off the queue */
 78              ResponderHeader Header = HeaderQueueWord.ResponderHeader;
 79              HeaderQueueReady = 1;
 80              /* Calculate checksums
 81               * IP checksum is calculated from scratch
 82               * 0x5501 is 0x4500 (version+header length) + 0x1000 (time to live) + 0x0001 (ICMP protocol). Identification and flags header fields are 0
 83               * ICMP checksum is calculated from original (presumably correct checksum) by adjusting it for replacing
 84               * echo request (8) with echo response (0) in high byte of 16-bit packet word
 85               */
 86              Bit[16] IPChecksum = ~InternetChecksum(0x5501, Header.IPTotalLength, Header.IPSource.Value, Header.IPDestination.Value);
 87              Bit[16] ICMPChecksum = InternetChecksum(Header.ICMPChecksum, 0x800);
 88              /* Start writing on the next step - checksum calculations are too slow to fit in same step as WriteFixedLength */
 89              step;
 90              /* Write header */
 91              WriteFixedLength(where: Network, what: EthernetIPAndICMP{
 92                  Ethernet: EthernetHeader{Destination: Header.EthernetDestination, Source: Header.EthernetSource, EtherType: ETHERTYPE_IP},
 93                  IP: IPHeader{Version: 4, HeaderLength: 5, HeaderChecksum: IPChecksum, TimeToLive: 0x10, TotalLength: Header.IPTotalLength,
 94                               Protocol: IP_PROTOCOL_ICMP, Source: Header.IPSource, Destination: Header.IPDestination},
 95                  ICMP: ICMPHeader{Type: ICMP_ECHO_RESPONSE, ICMPChecksum: ICMPChecksum}});
 96              while (true) {
 97                  /* Request body queue should not be empty by now because we are behind Receiver by at least 10 steps that it takes to
 98                   * write out headers
 99                   */
100                  BodyWord DataWord = BodyWord{};
101                  AssertingPop(where: BodyQueue, what: DataWord);
102                  WriteVariableLength(where: Network, what: DataWord);
103                  if (DataWord.Last) {
104                      break;
105                  }
106              }
107          }
108          step;
109      }
110  }
111  
112  system {
113      instance Receiver: PingResponderReceiver;
114      instance Sender: PingResponderSender;
115      instance HeaderQueue: Queue;
116      instance BodyQueue: Queue(capacity: 16);
117      /* Native module connecting to Ethernet port */
118      wire Ethernet.Receive -> Receiver.Network;
119      wire with backpressure Receiver.HeaderQueue -> HeaderQueue.Producer;
120      wire with backpressure HeaderQueue.Consumer -> Sender.HeaderQueue;
121      wire with backpressure Receiver.BodyQueue -> BodyQueue.Producer;
122      wire with backpressure BodyQueue.Consumer -> Sender.BodyQueue;
123      wire with backpressure Sender.Network -> Ethernet.Send;
124  }
125  
```

## How is this different from software?

Unlike software, which runs as a series of instructions on a CPU, a Flows program is compiled into a blueprint for a physical circuit
that is then loaded into the FPGA card. Each transform describes how the input signals are transformed into outputs using accumulated
state and becomes a dedicated circuit on the chip. All transforms run continuously in parallel and communicate using the connections
and queues listed in the system section.

<img src="documentation/Card.svg" width="600" height="440"/>

The second difference is timing. CPUs have many mechanisms that enable scalability of complexity but come at the cost
of deterministic timing:
* Caches (a fetch from memory can take anywhere from 4 cycles for L1 cache to 300+ cycles for a fetch from DRAM)
* Virtual memory (loading new page into TLB can take several hundred cycles due to multiple levels of paging)
* Interrupts/page protection faults (can take microseconds or even more for e.g. memory-mapped files)
* Memory-mapped I/O (PCIe devices) (hundreds of cycles once write buffers fill up)

FPGA does not have any of those opaque delays. Each step in FPGA generally takes a fixed amount of time (for the
transform that processes Ethernet data in particular it's approximately 3.1 nanoseconds). This is what the table in the
next section shows (click to expand) - the evolution of state over steps (collected from hardware, not a simulation).
Think of it as stepping through the program in a debugger. It is up to the programmer to describe what calculations take
place on each step.

Reading a header that arrives over several steps is handled by a macro; [this page](documentation/ReadFixedLength.md) shows how it
works step by step.

## Concurrent execution of transforms

The reply starts going out before the request has finished arriving. The sender begins transmitting 3 steps (9.3 ns)
after the ICMP type byte arrives, which is the first moment the program knows it's an echo request, while the rest of
the request is still being received. The gap in data sent is caused by Ethernet interface not being ready to accept more
data (counterpart of receive gap explained on [this page](documentation/ReadFixedLength.md)).

<table><tr><td rowspan=4 colspan=1>Time</td><td rowspan=1 colspan=3>Receiver</td><td rowspan=1 colspan=3>Ethernet</td><td rowspan=1 colspan=1>Sender</td></tr>
<tr><td rowspan=1 colspan=3>Inputs</td><td rowspan=1 colspan=3>Send</td><td rowspan=1 colspan=1>Inputs</td></tr>
<tr><td rowspan=1 colspan=3>Network</td><td rowspan=2 colspan=1>Data</td><td rowspan=2 colspan=1>Byte<br/>Count</td><td rowspan=2 colspan=1>Last</td><td rowspan=2 colspan=1>Network<br/>Ready</td></tr>
<tr><td rowspan=1 colspan=1>Data</td><td rowspan=1 colspan=1>Byte<br/>Count</td><td rowspan=1 colspan=1>Last</td></tr>
<tr><td><code>- 503,745,651</code></td><td><code>00000000</code></td><td><code>0</code></td><td><code>0</code></td><td><code>00000000</code></td><td><code>0</code></td><td><code>0</code></td><td><code>1</code></td></tr>
<tr><td><code>- 8</code></td><td><code>00005e00</code></td><td><code>4</code></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 7</code></td><td><code>53020000</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 6</code></td><td><code>5e005301</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 5</code></td><td><code>08004500</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 4</code></td><td><code>00544c5e</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 3</code></td><td><code>40004001</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 2</code></td><td><code>d9e30a00</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 1</code></td><td><code>00080a00</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code></code></td><td><code>00600800</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 1</code></td><td><code>4d780003</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 2</code></td><td><code>000223f0</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 3</code></td><td><code>eb6a0000</code></td><td></td><td></td><td><code>00005e00</code></td><td><code>4</code></td><td></td><td></td></tr>
<tr><td><code>+ 4</code></td><td><code>0000d354</code></td><td></td><td></td><td><code>53010000</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 5</code></td><td><code>09000000</code></td><td></td><td></td><td><code>5e005302</code></td><td></td><td></td><td><code>0</code></td></tr>
<tr><td><code>+ 6</code></td><td><code>00001011</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 7</code></td><td><code>12131415</code></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td></tr>
<tr><td><code>+ 8</code></td><td><code>16171819</code></td><td></td><td></td><td><code>08004500</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 9</code></td><td><code>1a1b1c1d</code></td><td></td><td></td><td><code>00540000</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 10</code></td><td><code>1e1f2021</code></td><td></td><td></td><td><code>00001001</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 11</code></td><td><code>00000000</code></td><td><code>0</code></td><td></td><td><code>96420a00</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 12</code></td><td></td><td></td><td></td><td><code>00600a00</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 13</code></td><td><code>22232425</code></td><td><code>4</code></td><td></td><td><code>00080000</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 14</code></td><td><code>26272829</code></td><td></td><td></td><td><code>55780003</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 15</code></td><td><code>2a2b2c2d</code></td><td></td><td></td><td><code>000223f0</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 16</code></td><td><code>2e2f3031</code></td><td></td><td></td><td><code>eb6a0000</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 17</code></td><td><code>00000000</code></td><td><code>0</code></td><td></td><td><code>0000d354</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 18</code></td><td><code>32333435</code></td><td><code>4</code></td><td></td><td><code>09000000</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 19</code></td><td><code>3637b8d3</code></td><td><code>2</code></td><td><code>1</code></td><td><code>00001011</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 20</code></td><td><code>00000000</code></td><td><code>0</code></td><td><code>0</code></td><td><code>12131415</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 21</code></td><td></td><td></td><td></td><td><code>16171819</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 22</code></td><td></td><td></td><td></td><td><code>1a1b1c1d</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 23</code></td><td></td><td></td><td></td><td><code>1e1f2021</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 24</code></td><td></td><td></td><td></td><td><code>22232425</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 25</code></td><td></td><td></td><td></td><td><code>26272829</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 26</code></td><td></td><td></td><td></td><td><code>2a2b2c2d</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 27</code></td><td></td><td></td><td></td><td><code>2e2f3031</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 28</code></td><td></td><td></td><td></td><td><code>32333435</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 29</code></td><td></td><td></td><td></td><td><code>3637b8d3</code></td><td><code>2</code></td><td><code>1</code></td><td><code>0</code></td></tr>
<tr><td><code>+ 31</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td></tr>
<tr><td><code>+ 32</code></td><td></td><td></td><td></td><td><code>00000000</code></td><td><code>0</code></td><td><code>0</code></td><td><code>0</code></td></tr>
<tr><td><code>+ 33</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td></tr>
</table>

## Where next?

Getting started
* [From source to trace](documentation/CompletePath.md) page shows how to install Flows, build the `PingResponder` example, run it on
  FPGA, collect the trace

Examples
* [Software-hardware co-design](documentation/MessageExchange.md) page shows how to exchange messages with host software.
* [Random access memory](documentation/RandomAccessMemory.md) page shows an example of simple service that uses RAM
* [Integrating Flows-generated modules with SystemVerilog](documentation/integratingWithSystemVerilog/IntegratingWithSystemVerilog.md)
  page shows how Flows transforms can be integrated with native SystemVerilog

Under the hood
* [Ethernet under the hood](documentation/Ethernet.md) page shows details of how Ethernet works below the packet level
* [How ReadFixedLength macro is implemented](documentation/ReadFixedLength.md) page shows what the `ReadFixedLength` macro expands 
  into
* [How the Flows compiler works](documentation/Compiler.md) page shows how Flows compiler transforms source code into SystemVerilog

## Status and known limitations

This is a personal research project built over about the equivalent of 6 months of full-time effort.
I have other projects competing for my time, so expect progress to be steady but not fast.

### Hardware and platform

* Alveo U50 only (other Alveo cards: needs a small change)
* One card per host (needs a small change)
* One 10 Gb Ethernet connection (needs a moderate change)
* PCIe interface is limited to basic read/write operations up to 64 bits (no atomics, no SSE/AVX wide reads/writes, etc).
  Unsupported operations on BAR 0 are left without completions and will likely hang the host.
* The kernel driver makes `/dev/fpga_dma_device` readable and writable by every local user, which is fine on a personal
  machine; on a shared one, restrict it with a udev rule (mode 0660 and a dedicated group)
* The Ethernet MAC/PCS doesn't handle errors yet: frames with bad FCS, runt/oversize frames and link loss are not
  detected or reported

### Language and compiler

* AssertingPush and AssertingPop don't end the step. If the same queue is pushed or popped twice in one step, both act
  on one slot: the later push replaces the earlier one, and the later pop reads the same element again. The compiler
  doesn't check this yet. `BlockingPush` and `BlockingPop` end the step after themselves, so they're safe to follow with
  another operation on that queue, but not to precede with an asserting one.
* Accessing a field of a `oneof` doesn't check which option is currently stored; reading the wrong option returns that
  option's bits reinterpreted
* `Push` works with wires with backpressure: a queue, `Ethernet.Send` or another transform. `Pop` works with those and
  also with plain wires, where it waits for a non-Blank word but the sender doesn't wait, so a word that arrives while
  the receiver isn't popping is lost. `Pop` needs a wire of type `BlankOrWord` (`oneof`); `Push` works with both
  `BlankOrWord` and `Word`
* Transforms that are declared but never instantiated are checked for errors but not generated

### Building

* Tested on specific versions of toolchain (Ubuntu 22.04, Vivado 2023.2, JDK 22+)
* Timing closure is not guaranteed (by design). When that happens, the editor shows the step and variables on the
  failing path [(more details on this page)](documentation/mappingTimingFailures/MappingTimingFailures.md).

### Future development

Flows is meant to grow as a platform: language, compiler, and tooling together. Planned directions:

* Language:
  * General Assert function
  * Verification of type-safe union option access (verifying type option before accessing fields)
  * Plugging of native SystemVerilog module into Flows project
* Compiler:
  * Liveness analysis (which registers need to be saved in which steps)
  * Read/Write macros unrolling to enhance timing
  * HBM/DDR support
  * Warning about overwriting port output in same step
  * True spatial layout for variables through creating a set of registers for each step
* Tooling:
  * Running Flows programs and collecting traces on CPU, without FPGA card
  * Visual composition of streaming computation pipelines

Tell me which of these would matter to you.

## Related approaches

Flows is not the first attempt to raise the level of hardware description. It was designed independently, and some of its ideas turn out to have close
relatives in earlier approaches. The quickest way to place it is to look at what the programmer writes by hand and what the tool derives:

| | Control flow (state machine) | Dataflow within a cycle | Timing (what happens in which cycle) |
|---|---|---|---|
| RTL (Verilog, VHDL, SystemVerilog) | manual | manual | manual |
| Handel-C | automated | avoided (one assignment per cycle) | implied by assignments |
| **Flows** | automated | automated | explicit (`step`) |
| High-level synthesis | automated | automated | automated (scheduler) |

Nearest neighbors, and how each differs:

* **High-level synthesis** (Vitis HLS, Catapult, Bambu): a scheduler decides which operation runs in which cycle, guided by pragmas. In Flows the
  programmer decides with `step`, and the trace shows exactly that schedule. HLS is a good fit for regular compute pipelines; Flows targets
  control-heavy logic such as protocol handling, where cycle-by-cycle behavior is the point. The two can coexist in one design.
* **Embedded hardware languages** (Chisel, SpinalHDL, Amaranth, Clash, Hardcaml): a host language (Scala, Python, Haskell, OCaml) generates RTL,
  which gives much better abstraction and reuse, but registers and state machines are still written by hand.
* **Bluespec**: hardware is described as guarded atomic rules, and the compiler decides which rules fire together in a cycle. Flows instead uses
  sequential code divided into steps.
* **Handel-C**: the closest relative - C-like code with control flow turned into hardware automatically. In Handel-C every assignment takes one
  clock cycle, so a chain of dependent assignments spans several cycles. In Flows any number of statements between two `step`s execute in the same
  cycle; the compiler merges them into one formula per variable (see the [compiler page](documentation/Compiler.md)).
* **Synchronous languages** (Lustre, Esterel, SCADE, and later Lucid Synchrone and Zélus), a largely French tradition: a program advances in
  discrete instants, and everything within an instant happens at once. Esterel is imperative, and its `pause` marks the boundary between instants
  much like `step` does in Flows; it was also compiled to circuits. Lustre describes programs as equations over streams of values, or flows.
  Flows arrives at the same synchronous model, in an imperative style close to Esterel's, and applies it to streaming data on FPGAs, with queues
  between transforms and traces from real hardware.
* **On-chip debugging** (Vivado ILA, Quartus SignalTap, Synopsys Identify): capture a window of netlist signals around a trigger. Flows builds
  tracing into the program itself and streams it to the host in terms of source lines, transforms and variables.

Also related: Spatial (Stanford), Calyx, Filament, PipelineC and Kôika. A longer comparison page is planned; if you know a neighbor that belongs
on this list, please tell me.

## Feedback and contact

Flows is a one-person project at this point, and the most useful thing you can give it is an honest reaction. I'm especially interested in hearing from:
* software engineers who tried FPGA development and gave up: did this get you further, and where did it lose you?
* FPGA engineers: where does this break down for the designs you build, and what would you need to see before using it on a real project?
* people who build or lead hardware teams: does this look like a faster path to productive engineers, or not?

I'm also glad to talk with anyone working on hardware/software co-design, low-latency systems, or synchronous languages,
whether or not it's about Flows. I'm planning a move to Paris and visit a few times a year; if you're there and working on any of this,
I'd be glad to meet.

* Email: <a href="mailto:flows.dsl@proton.me">flows.dsl@proton.me</a> (or open a GitHub issue/discussion). I read everything and reply.

## Acknowledgements

AMD, Alveo, Vivado and Vitis are trademarks of Advanced Micro Devices, Inc.
Flows builds on AMD's Vivado, PCIe and transceiver IP and the Alveo U50.

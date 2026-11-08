# Difference between how CPU and FPGA execute programs

Consider the GCD example:

<pre>
uint32_t gcd(uint32_t a, uint32_t b) {
  while (a != b) {
    if (a > b) {
      a = a-b;
    } else {
      b = b-a;
    }
  }
  return a | b;
}
</pre>

G++ generates the following code from it:

<pre>
   0x0000000000001180 <+0>:  cmp    %esi,%edi
   0x0000000000001182 <+2>:  je     0x119e <_Z3gcdjj+30>
   0x0000000000001184 <+4>:  nopl   0x0(%rax)                          // alignment no-op to align jump target address to 8 bytes
   0x0000000000001188 <+8>:  cmp    %edi,%esi
   0x000000000000118a <+10>: jae    0x1198 <_Z3gcdjj+24>
   0x000000000000118c <+12>: sub    %esi,%edi
   0x000000000000118e <+14>: cmp    %edi,%esi
   0x0000000000001190 <+16>: jne    0x1188 <_Z3gcdjj+8>
   0x0000000000001192 <+18>: mov    %esi,%eax
   0x0000000000001194 <+20>: ret    
   0x0000000000001195 <+21>: nopl   (%rax)                             // alignment no-op to align jump target address to 8 bytes
   0x0000000000001198 <+24>: sub    %edi,%esi
   0x000000000000119a <+26>: cmp    %esi,%edi
   0x000000000000119c <+28>: jne    0x1188 <_Z3gcdjj+8>
   0x000000000000119e <+30>: mov    %edi,%eax
   0x00000000000011a0 <+32>: ret    
</pre>

The state here is <code>ESI</code>, <code>EDI</code> and <code>RIP</code>. What the CPU does is fetch the next instruction, execute it, and repeat.

The same algorithm in Flows, as part of a small calculator that also multiplies (GCD is on lines 30–44):

```
  1  // SPDX-License-Identifier: Apache-2.0
  2  // Copyright 2026 Flows author <flows.dsl@proton.me>
  3  
  4  struct MultiplyRequest { A: Bit[32]; B: Bit[32]; }
  5  struct GCDRequest { A: Bit[32]; B: Bit[32]; }
  6  oneof CalculatorRequest { MultiplyRequest, GCDRequest }
  7  oneof BlankOrCalculatorRequest { Blank, CalculatorRequest }
  8  struct CalculatorResult { Value: Bit[32]; }
  9  oneof BlankOrCalculatorResult { Blank, CalculatorResult }
 10  
 11  transform CalculatorTransform (Inbox: BlankOrCalculatorRequest, Response: BlankOrCalculatorResult) {
 12      while (true) {
 13          CalculatorRequest Request = MultiplyRequest{};
 14          BlockingPop(where: Inbox, what: Request);
 15          if (Request is MultiplyRequest) {
 16              Bit[32] Product = 0;
 17              Bit[32] MultiplyA = Request.MultiplyRequest.A;
 18              Bit[32] MultiplyB = Request.MultiplyRequest.B;
 19              step;
 20              while (MultiplyB != 0) {
 21                  if (Slice(whole: MultiplyB, offsetInBits: 0, countInBits: 1) == 1) {
 22                      Product = Product + MultiplyA;
 23                  }
 24                  MultiplyA = MultiplyA << 1;
 25                  MultiplyB = MultiplyB >> 1;
 26                  step;
 27              }
 28              Response = CalculatorResult{Value: Product};
 29          } else {
 30              if (Request is GCDRequest) {
 31                  Bit[32] GCDA = Request.GCDRequest.A;
 32                  Bit[32] GCDB = Request.GCDRequest.B;
 33                  if (GCDA != 0 && GCDB != 0) {
 34                      step;
 35                      while (GCDA != GCDB) {
 36                          if (GCDA > GCDB) {
 37                              GCDA = GCDA-GCDB;
 38                          } else {
 39                              GCDB = GCDB-GCDA;
 40                          }
 41                          step;
 42                      }
 43                  }
 44                  Response = CalculatorResult{Value: GCDA | GCDB};
 45              }
 46          }
 47          step;
 48      }
 49  }
 50  
 51  system {
 52      instance Calculator: CalculatorTransform;
 53      instance CalculatorInbox: Queue;
 54      wire with backpressure HostMessageRouter.ToCalculatorInbox -> CalculatorInbox.Producer;
 55      wire with backpressure CalculatorInbox.Consumer -> Calculator.Inbox;
 56      wire Calculator.Response -> HostMessageRouter.FromCalculator;
 57  }
 58  
```

On an FPGA, there is no sequence of instructions stored in RAM. Instead, Flows generates the following set of formulas
that describe next value for each register:

<pre>
Condition1 = Request is GCDRequest
Condition2 = GCDA != GCDB
Condition3 = GCDA > GCDB

Next GCDA =
  Request.GCDRequest.A if (currently at line 14 after the pop) and Condition1
  GCDA-GCDB if (currently at line 34 or 41) and Condition2 and Condition3
  GCDA otherwise
Next GCDB =
  Request.GCDRequest.B if (currently at line 14 after the pop) and Condition1
  GCDB-GCDA if (currently at line 34 or 41) and Condition2 and !Condition3
  GCDB otherwise
</pre>

The state here is <code>GCDA</code>, <code>GCDB</code>, <code>Request</code>, <code>Currently at line 14</code>,
<code>Currently at line 34</code>, <code>Currently at line 41</code>. Line 14 has a `step` in expanded macro and lines
34 and 41 are the `step` statements, where the program waits for the next clock cycle; "currently at line 34" means the
program is stopped at that step.

One notable aspect of an FPGA (and hardware in general) is that every option for a formula is evaluated in parallel and
then final value is picked. Even if the next value for particular register happens to be the same as current value,
it is still assigned.

So what the Flows compiler does is transform the original source code into those formulas. [This page](Compiler.md) describes
in detail how (please note that it assumes familiarity with compiler construction).

## What the formulas become in hardware

Consider this code:

```
  1  // SPDX-License-Identifier: Apache-2.0
  2  // Copyright 2026 Flows author <flows.dsl@proton.me>
  3  
  4  struct SetIntervalCommand {
  5      Interval: Bit[32];
  6  }
  7  
  8  oneof BlankOrSetIntervalCommand { Blank, SetIntervalCommand }
  9  
 10  transform PingSenderTransform (NetworkOut: Network32Word, Inbox: BlankOrSetIntervalCommand) {
 11      Bit[32] Counter = 0;
 12      Bit[32] Interval = 32226562;
 13      while (true) {
 14          Counter = 0;
 15          step;
 16          while (Counter != Interval) {
 17              Counter = Counter+1;
 18              step;
 19          }
 20          step;
 21          if (InboxWord is SetIntervalCommand) {
 22              Counter = 0;
 23              Interval = InboxWord.SetIntervalCommand.Interval;
 24              InboxReady = 1;
 25          }
 26          step;
 27          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x00005e00, ByteCount: 4, Last: 0});
 28          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x53010000, ByteCount: 4, Last: 0});
 29          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x5e005302, ByteCount: 4, Last: 0});
 30          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x08004500, ByteCount: 4, Last: 0});
 31          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x00320000, ByteCount: 4, Last: 0});
 32          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x00004001, ByteCount: 4, Last: 0});
 33          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x66640a00, ByteCount: 4, Last: 0});
 34          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x00600a00, ByteCount: 4, Last: 0});
 35          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x00080800, ByteCount: 4, Last: 0});
 36          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x5b560001, ByteCount: 4, Last: 0});
 37          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x02030405, ByteCount: 4, Last: 0});
 38          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x06070809, ByteCount: 4, Last: 0});
 39          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x0a0b0c0d, ByteCount: 4, Last: 0});
 40          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x0e0f1011, ByteCount: 4, Last: 0});
 41          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x12131415, ByteCount: 4, Last: 0});
 42          BlockingPush(where: NetworkOut, what: Network32Word{Data: 0x16171819, ByteCount: 4, Last: 1});
 43      }
 44  }
 45  
 46  
 47  system {
 48      instance PingSender: PingSenderTransform;
 49      /* Native module connecting to Ethernet port */
 50      wire with backpressure PingSender.NetworkOut -> Ethernet.Send;
 51      /* and to PCIe host message dispatcher */
 52      instance PingSenderInbox: Queue;
 53      wire with backpressure HostMessageRouter.ToPingSenderInbox -> PingSenderInbox.Producer;
 54      wire with backpressure PingSenderInbox.Consumer -> PingSender.Inbox;
 55  }
 56  
```

Each BlockingPush on lines 27–42 either sends its word in the current step, if the receiver is ready, or waits. So each
gets two "currently at" registers named after its line: `Current_reg[A27_9readyStep]` (sent, moving on) and
`Current_reg[A27_9notReadyStep]` (waiting), through `A42_9…`. Since each push follows the previous one, the registers
form a chain gated by the receiver's Ready signal: a push's registers are fed by the previous push's ready register or
by its own waiting register.

![16 step registers chained Q → D](PeriodicPingerSchematic.svg)

Not shown: logic that generates the packet bytes from these registers, and the interval counter; dashed lines mark nets
with hidden connections.

# Random access memory

This page walks through the `RandomAccessMemoryDemo` example. The host writes 256 values into on-chip memory, then
asks for sums over address ranges. The example shows three things:

1. **Memory as a built-in instance.** `RandomAccessMemory` is declared like a `Queue`. Its address width and element
   type are inferred from the wires connected to it.
2. **A direct link with backpressure used as a semaphore.** Two transforms connected by `wire with backpressure` with
   no queue in between wait for each other and continue in the same step.
3. **A read burst at one address per step.** The loop that issues reads takes one step per iteration, as written, and a
   separate transform consumes the responses at the same rate.

## Flows side

```
  1  // SPDX-License-Identifier: Apache-2.0
  2  // Copyright 2026 Flows author <flows.dsl@proton.me>
  3  
  4  struct DemoMemoryAddress { Address: Bit[10]; }
  5  struct DemoMemoryValue { Value: Bit[32]; }
  6  struct DemoReadRequest { Address: DemoMemoryAddress; }
  7  oneof BlankOrDemoReadRequest { Blank, DemoReadRequest }
  8  struct DemoReadResponse { Value: DemoMemoryValue; }
  9  oneof BlankOrDemoReadResponse { Blank, DemoReadResponse }
 10  struct DemoWriteRequest { Address: DemoMemoryAddress; Value: DemoMemoryValue; }
 11  oneof BlankOrDemoWriteRequest { Blank, DemoWriteRequest }
 12  struct RangeSumRequest { Start: DemoMemoryAddress; End: DemoMemoryAddress; }
 13  oneof BlankOrRangeSumRequest { Blank, RangeSumRequest }
 14  oneof HostRequest { DemoWriteRequest, RangeSumRequest }
 15  oneof BlankOrHostRequest { Blank, HostRequest }
 16  struct RangeSumResponse { Sum: DemoMemoryValue; }
 17  oneof BlankOrRangeSumResponse { Blank, RangeSumResponse }
 18  
 19  transform RequestProcessorTransform (HostRequestPort: BlankOrHostRequest, MemoryReadRequestPort: BlankOrDemoReadRequest,
 20                                       MemoryWriteRequestPort: BlankOrDemoWriteRequest, RangeSumRequestPort: BlankOrRangeSumRequest) {
 21      while (true) {
 22          HostRequest Request = DemoWriteRequest{};
 23          BlockingPop(where: HostRequestPort, what: Request);
 24          if (Request is DemoWriteRequest) {
 25              MemoryWriteRequestPort = Request.DemoWriteRequest;
 26          } else {
 27              BlockingPush(where: RangeSumRequestPort, what: Request.RangeSumRequest);
 28              while (Request.RangeSumRequest.Start != Request.RangeSumRequest.End) {
 29                  MemoryReadRequestPort = DemoReadRequest{Address: Request.RangeSumRequest.Start};
 30                  Request = RangeSumRequest{Start: DemoMemoryAddress{Address: Request.RangeSumRequest.Start.Address+1}, End: Request.RangeSumRequest.End};
 31                  step;
 32              }
 33          }
 34      }
 35  }
 36  
 37  transform AccumulatorTransform (RangeSumRequestPort: BlankOrRangeSumRequest, MemoryReadResponse: BlankOrDemoReadResponse, HostResponsePort: BlankOrRangeSumResponse) {
 38      while (true) {
 39          RangeSumRequest Request = RangeSumRequest{};
 40          BlockingPop(where: RangeSumRequestPort, what: Request);
 41          RangeSumResponse Accumulated = RangeSumResponse{};
 42          while (Request.Start != Request.End) {
 43              DemoReadResponse ReadResponse = DemoReadResponse{};
 44              BlockingPop(where: MemoryReadResponse, what: ReadResponse);
 45              Accumulated = RangeSumResponse{Sum: DemoMemoryValue{Value: Accumulated.Sum.Value + ReadResponse.Value.Value}};
 46              Request = RangeSumRequest{Start: DemoMemoryAddress{Address: Request.Start.Address+1}, End: Request.End};
 47          }
 48          HostResponsePort = Accumulated;
 49          step;
 50      }
 51  }
 52  
 53  system {
 54      instance Memory: RandomAccessMemory;
 55      instance RequestProcessor: RequestProcessorTransform;
 56      instance Accumulator: AccumulatorTransform;
 57      instance RequestProcessorInbox: Queue;
 58      wire HostMessageRouter.ToRequestProcessorInbox -> RequestProcessorInbox.Producer;
 59      wire with backpressure RequestProcessorInbox.Consumer -> RequestProcessor.HostRequestPort;
 60      wire RequestProcessor.MemoryReadRequestPort -> Memory.ReadRequest;
 61      wire RequestProcessor.MemoryWriteRequestPort -> Memory.WriteRequest;
 62      wire with backpressure RequestProcessor.RangeSumRequestPort -> Accumulator.RangeSumRequestPort;
 63      wire Memory.ReadResponse -> Accumulator.MemoryReadResponse;
 64      wire Accumulator.HostResponsePort -> HostMessageRouter.FromAccumulator;
 65  }
```

`RequestProcessor` takes host requests from its inbox. It forwards a write straight to the memory (line 25). For a
range sum, it hands the range to `Accumulator` (line 27), then issues one read per address (lines 28–32).
`Accumulator` adds up the read responses and sends the sum to the host (line 48). The range includes `Start` and
excludes `End`.

## Memory as a built-in instance

Line 54 declares the memory. Like a `Queue`, it has no type parameters: the compiler reads them from the connected
port types (lines 60, 61, 63):

| Port group     | Direction | Expected type                                          | In this example    |
|----------------|-----------|--------------------------------------------------------|--------------------|
| `ReadRequest`  | in        | `Blank` or a struct with one field `Address`           | `DemoReadRequest`  |
| `ReadResponse` | out       | `Blank` or a struct with one field `Value`             | `DemoReadResponse` |
| `WriteRequest` | in        | `Blank` or a struct with fields `Address` and `Value`  | `DemoWriteRequest` |

`Address` must be a struct with one `Bit[N]` field, also called `Address`. N sets the memory size: here `Bit[10]` gives
1024 entries. `Value` can be any type: here it is a 32-bit `DemoMemoryValue`. All three ports must agree on the
address width and on the `Value` type, or compilation fails.

All three are plain wires. The memory accepts a read and a write in every cycle. A read's response comes out one cycle
later, and it carries `Blank` when no read was issued. The memory has no `Ready` signal and does not wait for the
receiver, so whoever reads `ReadResponse` must be listening when the responses arrive. The next section shows how the
example guarantees that.

## A direct link with backpressure used as a semaphore

Line 62 connects `RequestProcessor` to `Accumulator` with `wire with backpressure` and no queue in between. On such a
link, a `BlockingPush` (line 27) completes only in a step in which the other side executes a `BlockingPop` (line 40).
Both transforms then move on together.

That gives the ordering the memory needs:

* `RequestProcessor` cannot issue the first read of a range before `Accumulator` has accepted that range, so
  `Accumulator` is already waiting on `MemoryReadResponse` (line 44) when the first response comes out.
* If `Accumulator` is still busy with the previous range, for example sending its sum on line 48, the push on line 27
  waits. Reads for the next range don't start until it is done.

A queue on line 62 would not give this guarantee. `RequestProcessor` would push into the queue and start reading right
away, possibly while `Accumulator` was still finishing the previous range, and responses arriving then would be lost.

The link carries the whole `RangeSumRequest`, so `Accumulator` knows how many responses to expect. It counts them with
the same loop condition `RequestProcessor` uses (line 42 against line 28).

Together, the two links split the work the way a control plane and a data plane do. The control link on line 62 is
infrequent and handshaked: one word per range, and it says what comes next. The data path through the memory (lines 60
and 63) has no handshake and carries one word per cycle. It can run at full rate because the control link has already
made sure both sides agree on what to send and expect.

## A read burst at one address per step

The read loop on lines 28–32 has one `step` per iteration, so `RequestProcessor` issues one read per cycle for as long
as the range lasts. On the other side, `BlockingPop` on line 44 ends the step after itself, so `Accumulator` takes one
response per cycle and adds it in on line 45. Reads and additions overlap: while `Accumulator` adds the value for
address *k*, `RequestProcessor` is already requesting a later address.

The rate is visible in the source and needs no directive. In C++ HLS, the same loop is usually written as a single
function, and one read per cycle comes from a pipeline directive (`#pragma HLS PIPELINE II=1`) that the tool may or may
not manage to honor. Here the two halves of the pipeline are two transforms, and each loop iteration is one step by
construction.

### Independent of memory latency

Neither transform assumes how many cycles the memory takes. `RequestProcessor` never looks at responses, and
`Accumulator` waits for each response with `BlockingPop`, however long it takes. Responses only need to come back in
the order the reads were issued. So the same two transforms should work unchanged with memory whose latency is longer
or varies, such as DDR or HBM.

## C++ side

```
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

#include <unistd.h>

#include "fpga.h"

struct PrintingListener : fpga::FpgaIO::Listener
{
    void HandleError(fpga::FpgaIO::Error error) override
    {
        std::string description{fpga::FpgaIO::GetErrorDescription(error)};
        printf("Received error: %s\n", description.c_str());
    }

    void ReceiveMessageFromCMSBridge(const fpga::CMSReadResponse& response) override
    {
        printf("FPGA chip temperature: %d degrees Celsius\n", response.Value);
    }

    void ReceiveMessageFromAccumulator(const fpga::RangeSumResponse& result) override
    {
        printf("Result: %d\n", result.Sum.Value);
    }
};

int main()
{
    PrintingListener listener;
    std::unique_ptr<TaskQueue> taskQueue = std::make_unique<TaskQueue>();
    fpga::FpgaIO fpgaIO("/dev/fpga_dma_device", listener, "/tmp", taskQueue.get());
    fpgaIO.SendToHostMessageRouter(fpga::StartTracing{});
    for (uint16_t i = 0; i < 0x100; i++)
    {
        fpgaIO.SendToRequestProcessorInbox(fpga::DemoWriteRequest{
            .Address = {.Address = i}, .Value = {.Value = (uint32_t)i * i}
        });
    }
    fpgaIO.SendToRequestProcessorInbox(fpga::RangeSumRequest{
        .Start = {.Address = 3}, .End = {.Address = 7}
    });
    fpgaIO.SendToRequestProcessorInbox(fpga::RangeSumRequest{
    .Start = {.Address = 0}, .End = {.Address = 4}
});
    while (true)
    {
        fpgaIO.Poll();
        taskQueue->execute();
    }
}
```

The host writes `i * i` to addresses 0 through 255, then asks for two sums. The write and range-sum requests travel
through the same inbox, and `RequestProcessor` handles them in order, so all writes reach the memory before the first
read.

## Output

<pre>
Result: 86
Result: 14
</pre>

(9 + 16 + 25 + 36 = 86 for addresses 3 to 6, and 0 + 1 + 4 + 9 = 14 for addresses 0 to 3.)

## Trace

Program counter shows the syntactic location of the step being executed (e.g. 44:13 means line 44, position 13). An
empty cell means the value didn't change since the previous row. All values other than Time are shown in hex
(0x56 = 86, 0x0e = 14).

The trace starts with the writes. They arrive about 90 cycles apart, which is the rate the host sends them at, not a
limit of the memory. The range sum for addresses 3 to 6 then runs as follows:

* **+0:** `RequestProcessor` is waiting on line 23 when the `RangeSumRequest` arrives from the inbox.
* **+1:** `RequestProcessor` is at the push on line 27. `Accumulator` is at the pop on line 40, so the range appears on
  its `RangeSumRequestPort` input, and both continue in this same cycle. In the same cycle, `RequestProcessor` issues the
  read for address 3.
* **+2 to +4:** `RequestProcessor` issues one read per cycle, for addresses 4, 5 and 6. From +2 on, `Accumulator` waits
  on line 44, and each cycle the response to the previous cycle's read is on its `MemoryReadResponse` input: 9, 16, 25,
  36 at +2 to +5. `Ready` (the last `RequestProcessor` column) drops to 0, because `Accumulator` is no longer at line 40.
* **+5:** `Accumulator` takes the last response and sends the sum, 0x56 = 86, in the same cycle.
* **+6 and +7:** both transforms go back to waiting: `RequestProcessor` on line 23 and `Accumulator`, after the `step`
  on line 49, on line 40. `Ready` goes back to 1.

Four reads take four consecutive cycles, and the sum leaves in the cycle of the last response. The second request,
addresses 0 to 3, arrives at +93 and runs through the same pattern, ending with 0x0e = 14 at +98.

<table><tr><td rowspan=7 colspan=1>Time</td><td rowspan=7 colspan=1>Error</td><td rowspan=1 colspan=10>Accumulator</td><td rowspan=1 colspan=13>Request<br/>Processor</td><td rowspan=1 colspan=1>Range<br/>Sum<br/>Response</td></tr>
<tr><td rowspan=1 colspan=5>State</td><td rowspan=1 colspan=5>Inputs</td><td rowspan=1 colspan=6>State</td><td rowspan=1 colspan=7>Inputs</td><td rowspan=6 colspan=1>Sum</td></tr>
<tr><td rowspan=1 colspan=2>Request</td><td rowspan=1 colspan=1>Accumulated</td><td rowspan=1 colspan=1>Read<br/>Response</td><td rowspan=5 colspan=1>Program<br/>Counter</td><td rowspan=1 colspan=3>Range<br/>Sum<br/>Request<br/>Port<br/>Word</td><td rowspan=1 colspan=2>Memory<br/>Read<br/>Response</td><td rowspan=1 colspan=5>Request</td><td rowspan=5 colspan=1>Program<br/>Counter</td><td rowspan=1 colspan=6>Host<br/>Request<br/>Port<br/>Word</td><td rowspan=5 colspan=1>Range<br/>Sum<br/>Request<br/>Port<br/>Ready</td></tr>
<tr><td rowspan=1 colspan=1>Start</td><td rowspan=1 colspan=1>End</td><td rowspan=4 colspan=1>Sum</td><td rowspan=4 colspan=1>Value</td><td rowspan=4 colspan=1>Option</td><td rowspan=1 colspan=2>Range<br/>Sum<br/>Request</td><td rowspan=4 colspan=1>Option</td><td rowspan=1 colspan=1>Demo<br/>Read<br/>Response</td><td rowspan=4 colspan=1>Option</td><td rowspan=1 colspan=2>Demo<br/>Write<br/>Request</td><td rowspan=1 colspan=2>Range<br/>Sum<br/>Request</td><td rowspan=4 colspan=1>Option</td><td rowspan=1 colspan=5>Host<br/>Request</td></tr>
<tr><td rowspan=3 colspan=2>Address</td><td rowspan=1 colspan=1>Start</td><td rowspan=1 colspan=1>End</td><td rowspan=3 colspan=1>Value</td><td rowspan=1 colspan=1>Address</td><td rowspan=3 colspan=1>Value</td><td rowspan=1 colspan=1>Start</td><td rowspan=1 colspan=1>End</td><td rowspan=3 colspan=1>Option</td><td rowspan=1 colspan=2>Demo<br/>Write<br/>Request</td><td rowspan=1 colspan=2>Range<br/>Sum<br/>Request</td></tr>
<tr><td rowspan=2 colspan=2>Address</td><td rowspan=2 colspan=1>Address</td><td rowspan=2 colspan=2>Address</td><td rowspan=1 colspan=1>Address</td><td rowspan=2 colspan=1>Value</td><td rowspan=1 colspan=1>Start</td><td rowspan=1 colspan=1>End</td></tr>
<tr><td rowspan=1 colspan=1>Address</td><td rowspan=1 colspan=2>Address</td></tr>
<tr><td><code>- 23,856</code></td><td></td><td><code>000</code></td><td><code>000</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>40:9</code></td><td><code>Blank</code></td><td></td><td></td><td><code>Blank</code></td><td></td><td><code>DemoWriteRequest</code></td><td><code>000</code></td><td><code>00000000</code></td><td></td><td></td><td><code>23:9</code></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td><td></td></tr>
<tr><td><code>- 23,429</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>DemoWriteRequest</code></td><td><code>000</code></td><td><code>00000000</code></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 23,428</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 23,339</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>DemoWriteRequest</code></td><td><code>001</code></td><td><code>00000001</code></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 23,338</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td colspan="26" style="text-align: center">...</td></tr>
<tr><td><code>- 226</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>DemoWriteRequest</code></td><td><code>0fe</code></td><td><code>0000fc04</code></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 225</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 133</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>DemoWriteRequest</code></td><td><code>0ff</code></td><td><code>0000fe01</code></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>- 132</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code></code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>RangeSumRequest</code></td><td></td><td></td><td><code>003</code></td><td><code>007</code></td><td></td><td></td></tr>
<tr><td><code>+ 1</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>RangeSumRequest</code></td><td><code>003</code></td><td><code>007</code></td><td></td><td></td><td><code>RangeSumRequest</code></td><td></td><td></td><td><code>003</code></td><td><code>007</code></td><td><code>27:13</code></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 2</code></td><td></td><td><code>003</code></td><td><code>007</code></td><td></td><td></td><td><code>44:13</code></td><td><code>Blank</code></td><td></td><td></td><td><code>DemoReadResponse</code></td><td><code>00000009</code></td><td></td><td></td><td></td><td><code>004</code></td><td></td><td><code>31:17</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0</code></td><td></td></tr>
<tr><td><code>+ 3</code></td><td></td><td><code>004</code></td><td></td><td><code>00000009</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000010</code></td><td></td><td></td><td></td><td><code>005</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 4</code></td><td></td><td><code>005</code></td><td></td><td><code>00000019</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000019</code></td><td></td><td></td><td></td><td><code>006</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 5</code></td><td></td><td><code>006</code></td><td></td><td><code>00000032</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000024</code></td><td></td><td></td><td></td><td><code>007</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000056</code></td></tr>
<tr><td><code>+ 6</code></td><td></td><td><code>007</code></td><td></td><td><code>00000056</code></td><td><code>00000024</code></td><td><code>49:9</code></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td><code>DemoWriteRequest</code></td><td><code>000</code></td><td><code>00000000</code></td><td></td><td></td><td><code>23:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 7</code></td><td></td><td><code>000</code></td><td><code>000</code></td><td></td><td></td><td><code>40:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td><td></td></tr>
<tr><td><code>+ 93</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>HostRequest</code></td><td><code>RangeSumRequest</code></td><td></td><td></td><td><code>000</code></td><td><code>004</code></td><td></td><td></td></tr>
<tr><td><code>+ 94</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>RangeSumRequest</code></td><td><code>000</code></td><td><code>004</code></td><td></td><td></td><td><code>RangeSumRequest</code></td><td></td><td></td><td><code>000</code></td><td><code>004</code></td><td><code>27:13</code></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 95</code></td><td></td><td></td><td><code>004</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>44:13</code></td><td><code>Blank</code></td><td></td><td></td><td><code>DemoReadResponse</code></td><td><code>00000000</code></td><td></td><td></td><td></td><td><code>001</code></td><td></td><td><code>31:17</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0</code></td><td></td></tr>
<tr><td><code>+ 96</code></td><td></td><td><code>001</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000001</code></td><td></td><td></td><td></td><td><code>002</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 97</code></td><td></td><td><code>002</code></td><td></td><td><code>00000001</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000004</code></td><td></td><td></td><td></td><td><code>003</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 98</code></td><td></td><td><code>003</code></td><td></td><td><code>00000005</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000009</code></td><td></td><td></td><td></td><td><code>004</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000000e</code></td></tr>
<tr><td><code>+ 99</code></td><td></td><td><code>004</code></td><td></td><td><code>0000000e</code></td><td><code>00000009</code></td><td><code>49:9</code></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td><code>DemoWriteRequest</code></td><td><code>000</code></td><td><code>00000000</code></td><td></td><td></td><td><code>23:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 100</code></td><td></td><td><code>000</code></td><td><code>000</code></td><td></td><td></td><td><code>40:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>1</code></td><td></td></tr></table>

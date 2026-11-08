# Software-hardware co-design

This page demonstrates a Flows program integrating with host software to form a co-designed system. Basic plumbing (PCIe, host ↔ card communication protocol,
serializers, kernel driver) is taken care of by Flows runtime.

## Flows side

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

## C++ side

```
// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

#include <unistd.h>
#include "fpga.h"

struct PrintingListener : fpga::FpgaIO::Listener {
    void HandleError(fpga::FpgaIO::Error error) override {
        std::string description{fpga::FpgaIO::GetErrorDescription(error)};
        printf("Received error: %s\n", description.c_str());
    }

    void ReceiveMessageFromCMSBridge(const fpga::CMSReadResponse& response) override {
        printf("FPGA chip temperature: %d degrees Celsius\n", response.Value);
    }

    void ReceiveMessageFromCalculator(const fpga::CalculatorResult& result) override {
        printf("Result: %d\n", result.Value);
    }
};

int main() {
    PrintingListener listener;
    std::unique_ptr<TaskQueue> taskQueue = std::make_unique<TaskQueue>();
    fpga::FpgaIO fpgaIO("/dev/fpga_dma_device", listener, "/tmp", taskQueue.get());
    fpgaIO.SendToHostMessageRouter(fpga::StartTracing{});
    fpgaIO.SendToCalculatorInbox(fpga::GCDRequest{.A = 12300, .B = 41});
    fpgaIO.SendToCalculatorInbox(fpga::MultiplyRequest{.A = 31, .B = 53});
    while (true) {
        fpgaIO.Poll();
        taskQueue->execute();
    }
}
```

## Output

<pre>
Received result: 41
Received result: 1643
</pre>

## Trace

Program counter shows the syntactic location of the step being executed (e.g. 34:21 means line 34, position 21).
All values other than Time are shown in hex (0x300c = 12300, 0x29 = 41, 0x66b = 1643).

<table><tr><td rowspan=6 colspan=1>Time</td><td rowspan=6 colspan=1>Error</td><td rowspan=1 colspan=17>Calculator</td><td rowspan=6 colspan=1>Calculator<br/>Result</td></tr>
<tr><td rowspan=1 colspan=11>State</td><td rowspan=1 colspan=6>Inputs</td></tr>
<tr><td rowspan=1 colspan=5>Request</td><td rowspan=4 colspan=1>Product</td><td rowspan=4 colspan=1>MultiplyA</td><td rowspan=4 colspan=1>MultiplyB</td><td rowspan=4 colspan=1>GCDA</td><td rowspan=4 colspan=1>GCDB</td><td rowspan=4 colspan=1>Program<br/>Counter</td><td rowspan=1 colspan=6>Inbox<br/>Word</td></tr>
<tr><td rowspan=3 colspan=1>Option</td><td rowspan=1 colspan=2>Multiply<br/>Request</td><td rowspan=1 colspan=2>GCD<br/>Request</td><td rowspan=3 colspan=1>Option</td><td rowspan=1 colspan=5>Calculator<br/>Request</td></tr>
<tr><td rowspan=2 colspan=1>A</td><td rowspan=2 colspan=1>B</td><td rowspan=2 colspan=1>A</td><td rowspan=2 colspan=1>B</td><td rowspan=2 colspan=1>Option</td><td rowspan=1 colspan=2>Multiply<br/>Request</td><td rowspan=1 colspan=2>GCD<br/>Request</td></tr>
<tr><td rowspan=1 colspan=1>A</td><td rowspan=1 colspan=1>B</td><td rowspan=1 colspan=1>A</td><td rowspan=1 colspan=1>B</td></tr>
<tr><td><code>- 677</code></td><td></td><td><code>MultiplyRequest</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td></td><td></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>00000000</code></td><td><code>14:9</code></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code></code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>CalculatorRequest</code></td><td><code>GCDRequest</code></td><td></td><td></td><td><code>0000300c</code></td><td><code>00000029</code></td><td></td></tr>
<tr><td><code>+ 1</code></td><td></td><td><code>GCDRequest</code></td><td></td><td></td><td><code>0000300c</code></td><td><code>00000029</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 2</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000300c</code></td><td><code>00000029</code></td><td><code>34:21</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 3</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00002fe3</code></td><td></td><td><code>41:25</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 4</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00002fba</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 5</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00002f91</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td colspan="20" style="text-align: center">...</td></tr>
<tr><td><code>+ 276</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000042a</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 277</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000401</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 278</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000003d8</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 279</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000003af</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 280</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000386</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 281</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000035d</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 282</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000334</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 283</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000030b</code></td><td></td><td></td><td><code>CalculatorRequest</code></td><td><code>MultiplyRequest</code></td><td><code>0000001f</code></td><td><code>00000035</code></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 284</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000002e2</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 285</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000002b9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 286</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000290</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 287</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000267</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 288</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000023e</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 289</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000215</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 290</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000001ec</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 291</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000001c3</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 292</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000019a</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 293</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000171</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 294</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000148</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 295</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000011f</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 296</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000000f6</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 297</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000000cd</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 298</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000000a4</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 299</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000007b</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 300</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000052</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 301</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000029</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>00000029</code></td></tr>
<tr><td><code>+ 302</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>47:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 303</code></td><td></td><td><code>MultiplyRequest</code></td><td><code>0000001f</code></td><td><code>00000035</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>14:9</code></td><td><code>Blank</code></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 304</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000001f</code></td><td><code>00000035</code></td><td></td><td></td><td><code>19:13</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 305</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000001f</code></td><td><code>0000003e</code></td><td><code>0000001a</code></td><td></td><td></td><td><code>26:17</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 306</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000007c</code></td><td><code>0000000d</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 307</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000009b</code></td><td><code>000000f8</code></td><td><code>00000006</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 308</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>000001f0</code></td><td><code>00000003</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 309</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000028b</code></td><td><code>000003e0</code></td><td><code>00000001</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 310</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000066b</code></td><td><code>000007c0</code></td><td><code>00000000</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>0000066b</code></td></tr>
<tr><td><code>+ 311</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>47:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
<tr><td><code>+ 312</code></td><td></td><td></td><td><code>00000000</code></td><td><code>00000000</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td><td><code>14:9</code></td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
</table>

A couple of things to note here:

* Multiply request arrives from host CPU as Calculator transform is busy processing GCD request and sits in the queue until GCD request is finished
* GCD request is popped off as soon as transform gets started working on it but Multiply request stays once it arrives
  until transform is finished with GCD request

## What does compiler actually generate from Flows?

Compiler generates SystemVerilog, a hardware description language. There's more to it (e.g. different parts running at different speeds) but on a basic
level it describes two things:

* What do registers contain (e.g. Alveo U50 has 1,743,360 bits of registers)
* How they are combined with inputs (PCIe, Ethernet, other connections)

[This page](RTL.md) illustrates the difference between how FPGA and CPU execute programs

## How does the data get to/from the card?

Messages to the card are usually small, so the CPU writes them directly into a memory window on the card (memory-mapped I/O). Direct Memory Access
(DMA) would need a round trip, because the CPU can't start a DMA transfer itself because it has no instructions for it. Messages are serialized into
32-bit words, with fields packed in the order they are declared, starting with most significant bit, and zero-padded on the last word.

PCIe has a configuration mechanism called Base Address Register (BAR). Each card reports number and sizes of memory windows it needs during boot-up
sequence:

```
$ sudo lspci -vs 01:00.0
01:00.0 Memory controller: Xilinx Corporation Device 903f
	Subsystem: Xilinx Corporation Device 0007
	Flags: fast devsel, IOMMU group 12
	Memory at fc000000 (32-bit, non-prefetchable) [size=64K]
	Memory at fc010000 (32-bit, non-prefetchable) [size=4K]
	Capabilities: [40] Power Management version 3
	Capabilities: [70] Express Endpoint, MSI 00
	Capabilities: [100] Advanced Error Reporting
	Capabilities: [1c0] Secondary PCI Express
	Kernel driver in use: fpga_dma_driver
	Kernel modules: fpga_driver
```

The first window (64 KB long) is used for AMD `xbflash2` utility to load the new flash image onto the card.
The second window (4 KB long) is used to send messages to the card. For example, this message:

```
    fpgaIO.SendToCalculatorInbox(fpga::GCDRequest{.A = 12300, .B = 41});
```
is serialized as
```
60000601 80000005 20000000

01|1|0 0000 0000 0000 0000 0110 0000 0001   100|0 0000 0000 0000 0000 0000 0000 0101    001|0 0000 0000 0000 0000 0000 0000 0000

01                               Destination (00: HostMessageRouter, 01: CalculatorInbox, 10: CMSBridge)
1                                Oneof option (GCDRequest)
00000000000000000011000000001100 A: 0x300c = 12300
00000000000000000000000000101001 B: 0x29 = 41
```
by packing the fields from most significant bit to the least significant bit and then writing resulting 32-bit words to sequential addresses
in the 4 KB window, wrapping around at 2 KB (top half is reserved for control registers - base address and write limit).

A small kernel driver allocates a contiguous range of memory 1 MB long that serves as a buffer for messages from the card and maps it to virtual
address space of the process opening the device. During the startup, FPGA library obtains the address from the driver and sets an FPGA register
to that value so that the card knows where to write the messages. The card then batches the 32-bit words into groups of 16 words (64 bytes) and
issues a DMA request to write it to host's memory (this allows it to avoid running out of PCIe credits and maximize utilization of PCIe bus).
In order for the host to recognize that a new value has been written, the top bit is inverted each time the queue wraps around. The queue also
maintains the write limit that is periodically updated by software in order to avoid overflow if software fails to keep up. The write limit
register also serves as a heartbeat - if the host fails to write a value (even if it's the same) to write limit register, the card runtime
assumes that the control process has crashed and resets the variables and restarts FPGA program.

The compiler generates a transform called `HostMessageRouter` that is responsible for sending messages to Flows transforms, tracing their
state and sending messages back to the host. The entire state of each transform, its inputs and messages to `HostMessageRouter` is packed into
one long bit array, then sliced into channels that can be updated independently:
```
08000000

0|000 10|00 0000 0000 0000 0000 0000 0000

0                          Lap bit
00010                      2, channel number (5 bits)
00000000000000000000000000 New value
```
The width for channel number is the smallest value for which the entire state bit array can fit into addressing scheme:
<table>
<tr><td>Channel number width</td><td>Total state bit array that can fit into the addressing scheme</td></tr>
<tr><td>0 bits</td><td>(31-0)*2^0 = 31</td></tr>
<tr><td>1 bits</td><td>(31-1)*2^1 = 60</td></tr>
<tr><td>2 bits</td><td>(31-2)*2^2 = 116</td></tr>
<tr><td>3 bits</td><td>(31-3)*2^3 = 224</td></tr>
<tr><td colspan="2" style="text-align: center">...</td></tr>
<tr><td>26 bits</td><td>(31-26)*2^26 = 335,544,320</td></tr>
<tr><td>27 bits</td><td>(31-27)*2^27 = 536,870,912</td></tr>
<tr><td>28 bits</td><td>(31-28)*2^28 = 805,306,368</td></tr>
<tr><td>29 bits</td><td>(31-29)*2^29 = 1,073,741,824</td></tr>
<tr><td>30 bits</td><td>(31-30)*2^30 = 1,073,741,824</td></tr>
</table>

For the example above, channels are laid out like this:
<table>
<tr><td>19</td><td>25-0</td><td>Step counter</td></tr>
<tr><td>18</td><td>25-0</td><td>Error code</td></tr>
<tr><td>17</td><td>25-0</td><td>CMS Bridge response bits 31-6</td></tr>
<tr><td>16</td><td>25-0</td><td>CMS Bridge response bits 5-0, padded on the bottom with 20 zero bits</td></tr>
<tr><td>15</td><td>25-0</td><td>Calculator response bits 31-6</td></tr>
<tr><td>14</td><td>25-0</td><td>Calculator response bits 5-0, padded on the bottom with 20 zero bits</td></tr>
<tr><td rowspan="4">13</td><td>25</td><td>CMSBridge request is present</td></tr>
<tr><td>24-7</td><td>CMSBridge request read address (see <a href="https://docs.amd.com/r/en-US/pg348-cms-subsystem/Register-Space">CMS subsystem page for values</a>)</td></tr>
<tr><td>6</td><td>Calculator Request option (Multiply or GCD)</td></tr>
<tr><td>5-0</td><td>Calculator Request A bits 31-26</td></tr>
<tr><td>12</td><td>25-0</td><td>Calculator Request A bits 25-0</td></tr>
<tr><td>11</td><td>25-0</td><td>Calculator Request B bits 31-6</td></tr>
<tr><td rowspan="2">10</td><td>25-20</td><td>Calculator Request B bits 5-0</td></tr>
<tr><td>19-0</td><td>Calculator Product bits 31-12</td></tr>
<tr><td rowspan="2">9</td><td>25-14</td><td>Calculator Product bits 11-0</td></tr>
<tr><td>13-0</td><td>Calculator MultiplyA bits 31-18</td></tr>
<tr><td rowspan="2">8</td><td>25-8</td><td>Calculator MultiplyA bits 17-0</td></tr>
<tr><td>7-0</td><td>Calculator MultiplyB bits 31-24</td></tr>
<tr><td rowspan="2">7</td><td>25-2</td><td>Calculator MultiplyB bits 23-0</td></tr>
<tr><td>1-0</td><td>Calculator GCDA bits 31-30</td></tr>
<tr><td>6</td><td>25-0</td><td>Calculator GCDA bits 29-4</td></tr>
<tr><td rowspan="2">5</td><td>25-22</td><td>Calculator GCDA bits 3-0</td></tr>
<tr><td>21-0</td><td>Calculator GCDB bits 31-10</td></tr>
<tr><td rowspan="12">4</td><td>25-16</td><td>Calculator GCDB bits 9-0</td></tr>
<tr><td>15</td><td>Calculator currently at beginning (11:1)</td></tr>
<tr><td>14</td><td>Calculator currently at 14:9, waiting for a request</td></tr>
<tr><td>13</td><td>Calculator currently at 14:9, request popped</td></tr>
<tr><td>12</td><td>Calculator currently at 19:13</td></tr>
<tr><td>11</td><td>Calculator currently at 26:17</td></tr>
<tr><td>10</td><td>Calculator currently at 34:21</td></tr>
<tr><td>9</td><td>Calculator currently at 41:25</td></tr>
<tr><td>8</td><td>Calculator currently at 47:9</td></tr>
<tr><td>7</td><td>Calculator Inbox word is present</td></tr>
<tr><td>6</td><td>Calculator Inbox word option (Multiply or GCD)</td></tr>
<tr><td>5-0</td><td>Calculator Inbox word A bits 31-26</td></tr>
<tr><td>3</td><td>25-0</td><td>Calculator Inbox word A bits 25-0</td></tr>
<tr><td>2</td><td>25-0</td><td>Calculator Inbox word B bits 31-6</td></tr>
<tr><td rowspan="2">1</td><td>25-20</td><td>Calculator Inbox word B bits 5-0</td></tr>
<tr><td>19-0</td><td>Ethernet send Data bits 31-12</td></tr>
<tr><td rowspan="4">0</td><td>25-14</td><td>Ethernet send Data bits 11-0</td></tr>
<tr><td>13-11</td><td>Ethernet send ByteCount</td></tr>
<tr><td>10</td><td>Ethernet send Last</td></tr>
<tr><td>9-0</td><td>Zero padding</td></tr>
</table>

For tracing channels (0-13) `HostMessageRouter` compares the current value of traced state and input to its value on previous step and only
sends channels whose values have changed to host. For message channels (14-17), it sends values for all corresponding channels when Flows
program sets the value of output connection.

Step counter is increased on every step. It is sent and reset to 0 whenever there's new data on any of the channels, it reaches maximum value
or there is an error. The error code on channel 18 indicates the specific error (heartbeat timeout, queue overflow, etc).

## How does PCIe interface work?

When CPU writes a 32-bit word to a memory-mapped region, it sends a Transaction Level Packet (TLP) over PCIe. Here's an example of a write packet:
```
40000001 0000000f 01234564 89abcdef

010|0 0000| 0|000 |0000| 0|0|00| 00|00 0000 0001|   0000 0000 0000 0000| 0000 0000| 0000| 1111|   0000 0001 0010 0011 0100 0101 0110 01|00|    1110 1111 1100 1101 1010 1011 1000 1001|

010                                Format (3 32-bit header with data)
00000                              Type (Memory write request)
0                                  Reserved
000                                Traffic class
0000                               Reserved
0                                  TLP digest
0                                  Poisoned data
00                                 Attributes
00                                 Address translation (untranslated)
0000000001                         Length (1 32-bit word)
0000000000000000                   Requester ID
00000000                           Tag
0000                               Last byte enable (used for byte-granularity writes)
1111                               First byte enable (write all 4 bytes in 32 bit word)
000000010010001101000101011001     Top 30 bits of address
00                                 Reserved
11101111110011011010101110001001   New value (ef cd ab 89 because x86 inverts byte order)
```
AMD provides a building block that delivers the essential fields from TLP to the FPGA program.

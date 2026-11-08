# Integrating Flows-generated modules with SystemVerilog

Flows is friendly towards integration with native SystemVerilog modules. Individual transforms can be plugged into
native SystemVerilog projects on their own. For the `Calculator` example the module declaration (taken from generated
`CalculatorTransform.sv`) looks like this:

```systemverilog
module CalculatorTransform (
  input wire Clock, input wire SystemReset, input wire ErrorResetIn,
  output CalculatorTransformStateAndInputs Trace,
  input BlankOrCalculatorRequest InboxWord,
  output bit InboxReady,
  output BlankOrCalculatorResult Response,
  output bit Error);
```

It can be plugged into a simulation testbench. The easiest way is to add the testbench below as a simulation source to
the generated Vivado project for `Calculator`, which already contains the `Types` package (`Types.sv`) and
`CalculatorTransform.sv`, and set it as the simulation top:

```systemverilog
import Types::*;
module CalculatorTestTop;
bit Clock = 0; always #1 Clock = ~Clock;
bit Reset = 1;
BlankOrCalculatorRequest InboxWord = '0;   // Blank
bit InboxReady, Error;
BlankOrCalculatorResult Response;

CalculatorTransform Calculator(.Clock(Clock), .SystemReset(Reset), .ErrorResetIn(1'b0),
    .Trace(), .InboxWord(InboxWord), .InboxReady(InboxReady), .Response(Response), .Error(Error));

function automatic BlankOrCalculatorRequest GCD(bit[31:0] A, bit[31:0] B);
  BlankOrCalculatorRequest W = '0;
  W.Option = BlankOrCalculatorRequestOptionCalculatorRequest;
  W.Value.CalculatorRequest.Value.Option = CalculatorRequestOptionGCDRequest;
  W.Value.CalculatorRequest.Value.Value.GCDRequest.Value.A = A;
  W.Value.CalculatorRequest.Value.Value.GCDRequest.Value.B = B;
  return W;
endfunction

task automatic Send(BlankOrCalculatorRequest W);
  InboxWord = W;
  do @(posedge Clock); while (!InboxReady);
  InboxWord = '0;
endtask

initial begin
  repeat (2) @(posedge Clock); Reset = 0;
  Send(GCD(1230, 41));
end

always @(posedge Clock)
  if (Response.Option == BlankOrCalculatorResultOptionCalculatorResult) begin
    $display("Result: %0d", Response.Value.CalculatorResult.Value.Value);
    $finish;
  end
endmodule
```

Running the simulation produces this waveform:

<img src="CalculatorSimulation.png" width="1254" height="726"/>

The waveform illustrates several interesting things:
* Transitions between steps (and loop at 41:25) in the A step bits (one-hot FSM).
* AXI-style handshake - `InboxReady` stays asserted until `InboxWord` shows non-`Blank` option (outer `Option` field
  indicates non-emptiness of the queue and inner `Option` field indicates `GCDRequest` rather than `MultiplyRequest`).
* `Response` is non-blank (`Response.Option` is 1) for exactly one cycle - connection to `HostMessageRouter` is plain
  wire because `HostMessageRouter` buffers the messages internally.

Plugging native SystemVerilog modules into a Flows project is planned for a later stage.

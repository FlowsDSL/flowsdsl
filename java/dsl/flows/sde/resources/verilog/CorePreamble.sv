`default_nettype none

import Types::*;

module Core (
    input wire Clock, input wire Reset,
    input Network32Word Ethernet_Receive,
    input wire Ethernet_SendReady, output Network32Word Ethernet_SendWord,
    input wire ToCoreMessageValid, input ToCoreWord ToCoreMessageWord,
    input wire FromCoreQueueAlmostFull, output logic FromCoreMessageValid, output FromCoreWord FromCoreMessageWord,
    output BlankOrHBM28x32ReadRequest[31:0] HBMReadRequestWord, input wire[31:0] HBMReadRequestReady,
    input BlankOrHBM28x32ReadResponse[31:0] HBMReadResponseWord, output wire[31:0] HBMReadResponseReady,
    output BlankOrHBM28x32WriteRequestAddress[31:0] HBMWriteRequestAddressWord, input wire[31:0] HBMWriteRequestAddressReady,
    output BlankOrHBM28x32WriteRequestData[31:0] HBMWriteRequestDataWord, input wire[31:0] HBMWriteRequestDataReady,
    input BlankOrHBM28x32WriteResponse[31:0] HBMWriteResponseWord, output wire[31:0] HBMWriteResponseReady,
    input wire[1:0] satellite_gpio, input wire satellite_uart_rxd, output wire satellite_uart_txd,
    input wire Clock50MHz, input wire Reset50MHz);

typedef struct packed {
  bit ToCoreMessageValid;
  ToCoreWord ToCoreMessageWord;
  bit[1:0] FromCoreQueueAlmostFull;
  bit FromCoreMessageValid;
  FromCoreWord FromCoreMessageWord;
} State;
State Current, Next;

wire ErrorReset;
wire HostMessageDispatcherFromCoreMessageValid;
FromCoreWord HostMessageDispatcherFromCoreMessageWord;

assign FromCoreMessageValid = Current.FromCoreMessageValid;
assign FromCoreMessageWord = Current.FromCoreMessageWord;

bit Ethernet_Error;

always_comb
begin
  Next = Current;
  Next.ToCoreMessageValid = ToCoreMessageValid;
  Next.ToCoreMessageWord = ToCoreMessageWord;
  Next.FromCoreQueueAlmostFull = {Current.FromCoreQueueAlmostFull[0], FromCoreQueueAlmostFull};
  Next.FromCoreMessageValid = HostMessageDispatcherFromCoreMessageValid;
  Next.FromCoreMessageWord = HostMessageDispatcherFromCoreMessageWord;
  Ethernet_Error = 0;
end

always_ff @(posedge Clock)
begin
  Current <= Reset ? 0 : Next;
end

// the rest, including endmodule, appended by generator

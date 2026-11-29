typedef struct packed {
  bit NetworkReceiveValid;
  bit[31:0] NetworkReceiveData;
  Network32Word NetworkReceiveWithoutFCS;
} EthernetSendState;

EthernetSendState EthernetSendCurrent, EthernetSendNext;

wire[5:0] rxheader_out;
wire[1:0] rxdatavalid_out;
wire[1:0] rxheadervalid_out;

wire gtwiz_userclk_rx_usrclk2_out;
wire gtwiz_reset_rx_done_out;
wire gtwiz_userclk_tx_usrclk2_out;
wire gtwiz_reset_tx_done_out;
wire[127:0] gtwiz_userdata_rx_out;
wire[6:0] SendSequence;
wire ReceiveSlip;
wire SerializerDeserializerClock;

wire NetworkReceiveToSendFIFODataValid;
Network32Word NetworkReceiveToSendFIFODataOut;
wire NetworkReceiveToSendFIFOReadResetBusy;
Network32Word NetworkReceive0;
xpm_fifo_async #(.READ_MODE("fwft"), .WRITE_DATA_WIDTH($bits(Network32Word)), .READ_DATA_WIDTH ($bits(Network32Word)), .FIFO_WRITE_DEPTH(16), .USE_ADV_FEATURES("1002")) NetworkReceiveToSendQueue (
    .rst(~gtwiz_reset_rx_done_out),
    .wr_clk(gtwiz_userclk_rx_usrclk2_out), .wr_en((NetworkReceive0.ByteCount != 0) | NetworkReceive0.Last), .din(NetworkReceive0),
    .rd_clk(gtwiz_userclk_tx_usrclk2_out), .data_valid(NetworkReceiveToSendFIFODataValid), .rd_en(~NetworkReceiveToSendFIFOReadResetBusy), .rd_rst_busy(NetworkReceiveToSendFIFOReadResetBusy), .dout(NetworkReceiveToSendFIFODataOut));

Network32Word NetworkReceive0Swapped;
Network32Word NetworkSend0Swapped;
wire[31:0] UnscrambledRx0;
wire[5:0] TxHeader0;
wire[31:0] UnscrambledTx0;
wire[31:0] ScrambledTx0;

IBUFDS_GTE4 SerializerDeserializerClockBuffer (
    .I(SYNCE_CLK_P),
    .IB(SYNCE_CLK_N),
    .CEB(0),
    .O(SerializerDeserializerClock));

EthernetSerializerDeserializerBlock EthernetSerializerDeserializer (
    .gtwiz_userclk_tx_reset_in(0),
    .gtwiz_userclk_rx_reset_in(0),
    .gtwiz_reset_clk_freerun_in(Clock50MHz),
    .gtwiz_reset_all_in(Reset50MHz),
    .gtwiz_reset_tx_pll_and_datapath_in(0),
    .gtwiz_reset_tx_datapath_in(0),
    .gtwiz_reset_rx_pll_and_datapath_in(0),
    .gtwiz_reset_rx_datapath_in(0),
    .gtwiz_userdata_tx_in({4{ScrambledTx0}}),
    .gtrefclk00_in(SerializerDeserializerClock),
    .gtyrxn_in(gt_rxn_in),
    .gtyrxp_in(gt_rxp_in),
    .gtwiz_reset_rx_done_out(gtwiz_reset_rx_done_out),
    .gtwiz_userclk_rx_usrclk2_out(gtwiz_userclk_rx_usrclk2_out),
    .gtwiz_userdata_rx_out(gtwiz_userdata_rx_out),
    .gtwiz_reset_tx_done_out(gtwiz_reset_tx_done_out),
    .gtwiz_userclk_tx_usrclk2_out(gtwiz_userclk_tx_usrclk2_out),
    .rxdatavalid_out(rxdatavalid_out),
    .rxheadervalid_out(rxheadervalid_out),
    .rxgearboxslip_in(ReceiveSlip),
    .rxheader_out(rxheader_out),
    .txheader_in({4{TxHeader0}}),
    .txsequence_in({4{2'b0, SendSequence}}),
    .gtytxn_out(gt_txn_out),
    .gtytxp_out(gt_txp_out)
    );

EthernetPCSAndMAC EthernetPCSAndMACInstance (
    .SendClock(gtwiz_userclk_tx_usrclk2_out),
    .SendReset(~gtwiz_reset_tx_done_out),
    .SendHeader(TxHeader0),
    .SendSequenceOut(SendSequence),
    .SendReady(Ethernet_SendReady),
    .SendDataWord(UnscrambledTx0),
    .SendWord(NetworkSend0Swapped),
    .ReceiveClock(gtwiz_userclk_rx_usrclk2_out),
    .ReceiveReset(~gtwiz_reset_rx_done_out),
    .ReceiveHeaderValid(rxheadervalid_out[0]),
    .ReceiveHeaderWord(rxheader_out[1:0]),
    .ReceiveDataValid(rxdatavalid_out[0]),
    .ReceiveDataWord(UnscrambledRx0),
    .ReceiveWord(NetworkReceive0Swapped),
    .ReceiveSlip(ReceiveSlip));

ScramblerUnscrambler #(.UNSCRAMBLER(0)) EthernetScrambler (
    .Clock(gtwiz_userclk_tx_usrclk2_out),
    .Reset(~gtwiz_reset_tx_done_out),
    .Advance(SendSequence != 32),
    .DataIn(UnscrambledTx0),
    .DataOut(ScrambledTx0));

ScramblerUnscrambler #(.UNSCRAMBLER(1)) EthernetUnscrambler (
    .Clock(gtwiz_userclk_rx_usrclk2_out),
    .Reset(~gtwiz_reset_rx_done_out),
    .Advance(rxdatavalid_out[0]),
    .DataIn(gtwiz_userdata_rx_out[31:0]),
    .DataOut(UnscrambledRx0));

assign NetworkSend0Swapped.Data[7:0] = Ethernet_SendWord.Data[31:24];
assign NetworkSend0Swapped.Data[15:8] = Ethernet_SendWord.Data[23:16];
assign NetworkSend0Swapped.Data[23:16] = Ethernet_SendWord.Data[15:8];
assign NetworkSend0Swapped.Data[31:24] = Ethernet_SendWord.Data[7:0];
assign NetworkSend0Swapped.ByteCount = Ethernet_SendWord.ByteCount;
assign NetworkSend0Swapped.Last = Ethernet_SendWord.Last;

assign NetworkReceive0.Data[7:0] = NetworkReceive0Swapped.Data[31:24];
assign NetworkReceive0.Data[15:8] = NetworkReceive0Swapped.Data[23:16];
assign NetworkReceive0.Data[23:16] = NetworkReceive0Swapped.Data[15:8];
assign NetworkReceive0.Data[31:24] = NetworkReceive0Swapped.Data[7:0];
assign NetworkReceive0.ByteCount = NetworkReceive0Swapped.ByteCount;
assign NetworkReceive0.Last = NetworkReceive0Swapped.Last;

assign CoreClock = gtwiz_userclk_tx_usrclk2_out;
assign CoreReset = ~gtwiz_reset_tx_done_out;
assign Ethernet_Receive = EthernetSendCurrent.NetworkReceiveWithoutFCS;

always_comb
begin
  EthernetSendNext = EthernetSendCurrent;
  EthernetSendNext.NetworkReceiveWithoutFCS = 0;
  if (NetworkReceiveToSendFIFODataValid)
  begin
    EthernetSendNext.NetworkReceiveValid = !NetworkReceiveToSendFIFODataOut.Last;
    EthernetSendNext.NetworkReceiveData = NetworkReceiveToSendFIFODataOut.Data;
    if (EthernetSendCurrent.NetworkReceiveValid)
    begin
      EthernetSendNext.NetworkReceiveWithoutFCS.Data = EthernetSendCurrent.NetworkReceiveData;
      EthernetSendNext.NetworkReceiveWithoutFCS.ByteCount = NetworkReceiveToSendFIFODataOut.ByteCount;
      EthernetSendNext.NetworkReceiveWithoutFCS.Last = NetworkReceiveToSendFIFODataOut.Last;
    end
  end
end

always_ff @(posedge gtwiz_userclk_tx_usrclk2_out)
begin
    EthernetSendCurrent <= gtwiz_reset_tx_done_out ? EthernetSendNext : 0;
end

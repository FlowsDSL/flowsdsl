// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.generator;

import dsl.flows.sde.models.*;

import java.io.IOException;
import java.io.PrintStream;
import java.util.Map;

public class CoreModuleGenerator {
    static void generateCoreModule(String outputDirectory, CompilationElements compilationElements) throws IOException {
        try (PrintStream top = new PrintStream(outputDirectory + "/Core.sv")) {
            Generator.include(top, "verilog/CorePreamble.sv");
            if (compilationElements.includeRawEthernetFrames) {
                top.println("""
                        logic[33:0] RawUnscrambledEthernetReceiveSideReg;
                        wire RawUnscrambledEthernetFIFOReadResetBusy;
                        wire[65:0] RawUnscrambledEthernetFIFODataOut;
                        wire RawUnscrambledEthernetFIFODataValid;
                        logic[65:0] RawUnscrambledEthernetSendSideReg;
                        
                        xpm_fifo_async #(.READ_MODE("fwft"), .WRITE_DATA_WIDTH(66), .READ_DATA_WIDTH (66), .FIFO_WRITE_DEPTH(16), .USE_ADV_FEATURES("1002")) RawUnscrambledEthernetQueue (
                            .rst(NetworkReceiveReset),
                            .wr_clk(NetworkReceiveClock), .wr_en(rxdatavalid_out & !rxheadervalid_out), .din({RawUnscrambledEthernetReceiveSideReg[32+:2], UnscrambledRx, RawUnscrambledEthernetReceiveSideReg[0+:32]}),
                            .rd_clk(NetworkSendClock), .rd_en(~RawUnscrambledEthernetFIFOReadResetBusy), .rd_rst_busy(RawUnscrambledEthernetFIFOReadResetBusy), .data_valid(RawUnscrambledEthernetFIFODataValid), .dout(RawUnscrambledEthernetFIFODataOut));
                        
                        always_ff @(posedge NetworkReceiveClock)
                        begin
                            RawUnscrambledEthernetReceiveSideReg <= NetworkReceiveReset ? 0 : {rxheadervalid_out ? rxheader_out : RawUnscrambledEthernetReceiveSideReg[32+:2],
                                rxdatavalid_out & rxheadervalid_out ? UnscrambledRx : RawUnscrambledEthernetReceiveSideReg[0+:32]};
                        end
                        
                        always_ff @(posedge NetworkSendClock)
                        begin
                            RawUnscrambledEthernetSendSideReg <= NetworkSendReset ? 0 : (RawUnscrambledEthernetFIFODataValid ? RawUnscrambledEthernetFIFODataOut : RawUnscrambledEthernetSendSideReg);
                        end
                        """);
            }
            if (compilationElements.includeTracing) {
                top.println("TraceWord Trace;");
            }
            for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
                if (entry.getKey().equals("Ethernet")) {
                    continue;
                }
                for (PortGroup portGroup : entry.getValue().resolvedTransform.portGroups) {
                    if (portGroup.connectionKind != null && portGroup.portA.direction == PortDirection.Output) {
                        String fullSourceName = entry.getKey() + "_" + portGroup.name;
                        if (portGroup.connectionKind == Connection.Kind.WireWithBackpressure) {
                            top.println(portGroup.portA.typeReference.name + " " + fullSourceName + "Word;");
                            top.println("wire " + fullSourceName + "Ready;");
                        } else {
                            top.println(portGroup.portA.typeReference.toSVString() + " " + fullSourceName + ";");
                        }
                    }
                }
            }
            for (Connection connection : compilationElements.systemArchitecture.connections) {
                if (connection.destination.instanceName.equals("Ethernet") &&
                        connection.destination.portGroupName.equals("Send")) {
                    if (compilationElements.includeTracing) {
                        top.println("assign Trace.Ethernet.Send = " + connection.getFullSourceName() + "Word;");
                    }
                    top.println("assign NetworkSendWord = " + connection.getFullSourceName() + "Word;");
                    if (compilationElements.includeRawEthernetFrames) {
                        top.println("assign Trace.RawUnscrambledEthernet = RawUnscrambledEthernetSendSideReg;");
                    }
                    top.println("assign " + connection.getFullSourceName() + "Ready = NetworkSendReady;");
                }
            }
            for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
                if (entry.getKey().equals("Ethernet")) {
                    continue;
                }
                top.print(entry.getValue().transformName);
                if (entry.getValue().transformName.equals(Transform.QUEUE)) {
                    Long capacity = entry.getValue().parameters.getOrDefault("capacity", 8L);
                    top.print(" #(.ELEMENT_SIZE($bits(" + entry.getValue().inferredQueuePortGroupType.name +
                            ")-1), .ADDRESS_WIDTH(" + (64 - Long.numberOfLeadingZeros(capacity - 1)) + "))");
                } else if (entry.getValue().transformName.equals(Transform.RAM)) {
                    top.print(" #(.VALUE_WIDTH(" + entry.getValue().inferredRAMValueType.totalBits() +
                            "), .ADDRESS_WIDTH(" + entry.getValue().inferredAddressWidth + "))");
                }
                top.print(" " + entry.getKey() + "\n  (.Clock(NetworkSendClock)");
                if (!entry.getValue().transformName.equals(Transform.RAM)) {
                    top.print(", .SystemReset(NetworkSendReset), .ErrorResetIn(ErrorReset)");
                }
                if (entry.getKey().equals("CMSBridge")) {
                    top.print(
                            ",\n    .Clock50MHz(Clock50MHz), .Reset50MHz(Reset50MHz), .satellite_gpio(satellite_gpio), .satellite_uart_rxd(satellite_uart_rxd), .satellite_uart_txd(satellite_uart_txd)");
                }
                if (entry.getValue() == compilationElements.systemArchitecture.hostMessageRouter) {
                    top.print(
                            ",\n    .ToCoreMessageValid(NetworkSendCurrent.ToCoreMessageValid), .ToCoreMessageWord(NetworkSendCurrent.ToCoreMessageWord)");
                    top.print(
                            ",\n    .FromCoreQueueAlmostFull(NetworkSendCurrent.FromCoreQueueAlmostFull[1]), .FromCoreMessageValid(HostMessageDispatcherFromCoreMessageValid), .FromCoreMessageWord(HostMessageDispatcherFromCoreMessageWord)");
                    for (Map.Entry<String, Instance> instanceEntry : compilationElements.systemArchitecture.instances.entrySet()) {
                        if (instanceEntry.getValue().resolvedTransform.errorPort != null) {
                            top.print(",\n    ." + instanceEntry.getKey() + "Error(" + instanceEntry.getKey() +
                                    "_Error)");
                        }
                    }
                    top.print(",\n    .ErrorResetOut(ErrorReset)");
                    if (compilationElements.includeTracing) {
                        top.print(", .Trace(Trace)");
                    }
                } else if (compilationElements.includeTracing &&
                        !entry.getValue().transformName.equals(Transform.QUEUE) &&
                        !entry.getValue().transformName.equals(Transform.RAM)) {
                    top.print(",\n    .Trace(Trace." + entry.getKey() + ")");
                }
                for (PortGroup portGroup : entry.getValue().resolvedTransform.portGroups) {
                    if (portGroup.connectionKind != null && portGroup.portA.direction == PortDirection.Output) {
                        String fullSourceName = entry.getKey() + "_" + portGroup.name;
                        if (portGroup.connectionKind == Connection.Kind.WireWithBackpressure) {
                            top.print(",\n    ." + portGroup.name + "Word(" + fullSourceName + "Word)");
                            top.print(",\n    ." + portGroup.name + "Ready(" + fullSourceName + "Ready)");
                        } else {
                            top.print(",\n    ." + portGroup.name + "(" + fullSourceName + ")");
                        }
                    }
                }
                for (Connection connection : entry.getValue().connectionsWithInstanceAsDestination) {
                    if (connection.source.resolvedInstance ==
                            compilationElements.systemArchitecture.hostMessageRouter &&
                            entry.getValue().transformName.equals(Transform.QUEUE)) {
                        top.print(",\n    ." + connection.destination.portGroupName + "Word(" +
                                connection.getFullSourceName() + ")");
                    } else if (connection.kind == Connection.Kind.WireWithBackpressure) {
                        top.print(",\n    ." + connection.destination.portGroupName + "Word(" +
                                connection.getFullSourceName() + "Word)");
                        top.print(",\n    ." + connection.destination.portGroupName + "Ready(" +
                                connection.getFullSourceName() + "Ready)");
                    } else {
                        top.print(",\n    ." + connection.destination.portGroupName + "(" +
                                connection.getFullSourceName() + ")");
                    }
                }
                top.println(");");
            }
            top.println("""
                    endmodule
                    `default_nettype wire
                    """);
        }
    }
}

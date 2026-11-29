// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.generator;

import dsl.flows.sde.models.*;

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

public class CoreModuleGenerator {
    static void generateCoreModule(String outputDirectory, CompilationElements compilationElements) throws IOException {
        try (PrintStream top = new PrintStream(outputDirectory + "/Core.sv")) {
            Generator.include(top, "verilog/CorePreamble.sv");
            if (compilationElements.includeTracing) {
                top.println("TraceWord Trace;");
            }
            for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
                if (entry.getKey().equals(Instance.ETHERNET)) {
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
            if (compilationElements.systemArchitecture.includeEthernet) {
                ArrayList<Connection> ethernetConnections = compilationElements.systemArchitecture.instances.get(
                        Instance.ETHERNET).connectionsWithInstanceAsDestination;
                if (ethernetConnections.size() != 1 ||
                        !ethernetConnections.getFirst().destination.portGroupName.equals("Send")) {
                    throw new RuntimeException("Internal error, Ethernet missing port group 'Send'");
                }
                Connection connection = ethernetConnections.getFirst();
                if (compilationElements.includeTracing) {
                    top.println("assign Trace.Ethernet.Send = " + connection.getFullSourceName() + "Word;");
                }
                top.println("assign Ethernet_SendWord = " + connection.getFullSourceName() + "Word;");
                top.println("assign " + connection.getFullSourceName() + "Ready = Ethernet_SendReady;");
            }
            for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
                if (entry.getKey().equals(Instance.ETHERNET) || entry.getValue().resolvedTransform ==
                        compilationElements.systemArchitecture.hbmChannelTransform) {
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
                top.print(" " + entry.getKey() + "\n  (.Clock(Clock)");
                if (!entry.getValue().transformName.equals(Transform.RAM)) {
                    top.print(", .SystemReset(Reset), .ErrorResetIn(ErrorReset)");
                }
                if (entry.getKey().equals("CMSBridge")) {
                    top.print(
                            ",\n    .Clock50MHz(Clock50MHz), .Reset50MHz(Reset50MHz), .satellite_gpio(satellite_gpio), .satellite_uart_rxd(satellite_uart_rxd), .satellite_uart_txd(satellite_uart_txd)");
                }
                if (entry.getValue() == compilationElements.systemArchitecture.hostMessageRouter) {
                    top.print(
                            ",\n    .ToCoreMessageValid(Current.ToCoreMessageValid), .ToCoreMessageWord(Current.ToCoreMessageWord)");
                    top.print(
                            ",\n    .FromCoreQueueAlmostFull(Current.FromCoreQueueAlmostFull[1]), .FromCoreMessageValid(HostMessageDispatcherFromCoreMessageValid), .FromCoreMessageWord(HostMessageDispatcherFromCoreMessageWord)");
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
            if (compilationElements.systemArchitecture.includeHBM) {
                for (int channel = 0; channel < SystemArchitecture.HBM_CHANNELS; channel++) {
                    Instance instance = compilationElements.systemArchitecture.instances.get(
                            SystemArchitecture.getHBMChannelInstanceName(channel));
                    Map<String, Connection> connectionMap = new TreeMap<>();
                    for (Connection connection : instance.connectionsWithInstanceAsDestination) {
                        connectionMap.put(connection.destination.portGroupName, connection);
                    }
                    for (Connection connection : instance.connectionsWithInstanceAsSource) {
                        connectionMap.put(connection.source.portGroupName, connection);
                    }
                    for (PortGroup portGroup : instance.resolvedTransform.portGroups) {
                        assignHBMPort(top, portGroup.portA, connectionMap.get(portGroup.name), "Word", channel);
                        assignHBMPort(top, portGroup.portB, connectionMap.get(portGroup.name), "Ready", channel);
                    }
                }
            }
            top.println("""
                    endmodule
                    `default_nettype wire
                    """);
        }
    }

    private static void assignHBMPort(PrintStream top, Port port, Connection connection, String portNameSuffix,
                                      int channel) {
        if (port.direction == PortDirection.Input) {
            top.println("assign HBM" + port.name + "[" + channel + "] = " +
                    (connection != null ? connection.getFullSourceName() + portNameSuffix : "0") + ";");
        } else if (connection != null) {
            top.println(
                    "assign " + connection.getFullSourceName() + portNameSuffix + " = HBM" + port.name + "[" + channel +
                            "];");
        }
    }
}

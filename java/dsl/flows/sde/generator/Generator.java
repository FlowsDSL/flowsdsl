// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.generator;

import dsl.flows.sde.models.*;
import dsl.flows.sde.models.statements.*;
import dsl.flows.sde.models.terminals.*;
import dsl.flows.sde.resources.ResourceAnchor;

import java.io.*;
import java.util.Map;
import java.util.function.BiConsumer;

public final class Generator {
    public final String outputDirectory;
    public final CompilationElements compilationElements;

    public Generator(String outputDirectory, CompilationElements compilationElements) {
        this.outputDirectory = outputDirectory + (compilationElements.includeTracing ? "/withTrace" : "/withoutTrace");
        this.compilationElements = compilationElements;
    }

    public void generate() throws IOException, IllegalAccessException {
        new File(outputDirectory).mkdirs();
        TypesModuleGenerator.generateTypesModule(outputDirectory, compilationElements,
                MessageEncoders.generateMessageEncoders(compilationElements, outputDirectory));
        copy("tcl/Compile.tcl", outputDirectory + "/Compile.tcl");
        try (PrintStream out = new PrintStream(new FileOutputStream(outputDirectory + "/Top.sv"))) {
            include(out, "verilog/TopFragmentA.sv");
            if (compilationElements.systemArchitecture.includeEthernet) {
                include(out, "verilog/TopFragmentAEthernet.sv");
            }
            include(out, "verilog/TopFragmentB.sv");
            include(out, "verilog/TopFragmentB" + (compilationElements.systemArchitecture.includeEthernet ? "" : "No") +
                    "Ethernet.sv");
            if (compilationElements.systemArchitecture.includeHBM) {
                out.print("""
                        wire[1:0] DRAMCatTrip;
                        assign hbm_cattrip = |DRAMCatTrip;
                        
                        HighBandwidthMemoryBlock HighBandwidthMemory(
                            .HBM_REF_CLK_0(ReferenceClock100MHz),
                            .HBM_REF_CLK_1(ReferenceClock100MHz),
                            .APB_0_PCLK(Clock50MHz),
                            .APB_0_PRESET_N(Reset50MHzNegative),
                            .APB_1_PCLK(Clock50MHz),
                            .APB_1_PRESET_N(Reset50MHzNegative),
                        """);
                for (int channel = 0; channel < SystemArchitecture.HBM_CHANNELS; channel++) {
                    out.format("""
                            .AXI_%02d_ACLK(CoreClock), .AXI_%02d_ARESET_N(~CoreReset), .AXI_%02d_ARBURST(1), .AXI_%02d_ARSIZE(5), .AXI_%02d_AWBURST(1), .AXI_%02d_AWSIZE(5), .AXI_%02d_WSTRB(32'hffffffff),
                            .AXI_%02d_ARADDR({HBMReadRequestWord[%d].Value.HBM28x32ReadRequest.Value.Address, 5'b0}),
                            .AXI_%02d_ARID(HBMReadRequestWord[%d].Value.HBM28x32ReadRequest.Value.Tag),
                            .AXI_%02d_ARLEN(HBMReadRequestWord[%d].Value.HBM28x32ReadRequest.Value.LengthMinus1),
                            .AXI_%02d_ARVALID(HBMReadRequestWord[%d].Option),
                            .AXI_%02d_ARREADY(HBMReadRequestReady[%d]),

                            .AXI_%02d_RREADY(HBMReadResponseReady[%d]),
                            .AXI_%02d_RVALID(HBMReadResponseWord[%d].Option),
                            .AXI_%02d_RID(HBMReadResponseWord[%d].Value.HBM28x32ReadResponse.Value.Tag),
                            .AXI_%02d_RDATA(HBMReadResponseWord[%d].Value.HBM28x32ReadResponse.Value.Value),
                            .AXI_%02d_RLAST(HBMReadResponseWord[%d].Value.HBM28x32ReadResponse.Value.Last),
                        
                            .AXI_%02d_AWADDR({HBMWriteRequestAddressWord[%d].Value.HBM28x32WriteRequestAddress.Value.Address, 5'b0}),
                            .AXI_%02d_AWID(HBMWriteRequestAddressWord[%d].Value.HBM28x32WriteRequestAddress.Value.Tag),
                            .AXI_%02d_AWLEN(HBMWriteRequestAddressWord[%d].Value.HBM28x32WriteRequestAddress.Value.LengthMinus1),
                            .AXI_%02d_AWVALID(HBMWriteRequestAddressWord[%d].Option),
                            .AXI_%02d_AWREADY(HBMWriteRequestAddressReady[%d]),
                        
                            .AXI_%02d_WDATA(HBMWriteRequestDataWord[%d].Value.HBM28x32WriteRequestData.Value.Value),
                            .AXI_%02d_WLAST(HBMWriteRequestDataWord[%d].Value.HBM28x32WriteRequestData.Value.Last),
                            .AXI_%02d_WDATA_PARITY(0),
                            .AXI_%02d_WVALID(HBMWriteRequestDataWord[%d].Option),
                            .AXI_%02d_WREADY(HBMWriteRequestDataReady[%d]),
                        
                            .AXI_%02d_BREADY(HBMWriteResponseReady[%d]),
                            .AXI_%02d_BVALID(HBMWriteResponseWord[%d].Option),
                            .AXI_%02d_BID(HBMWriteResponseWord[%d].Value.HBM28x32WriteResponse.Value.Tag),
                            """, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel,
                            channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel, channel,
                            channel, channel, channel, channel, channel, channel, channel, channel);
                }
                out.print("""
                        .DRAM_0_STAT_CATTRIP(DRAMCatTrip[0]),
                        .DRAM_1_STAT_CATTRIP(DRAMCatTrip[1]));
                        """);
            } else {
                out.println("assign hbm_cattrip = 0;");
            }
            out.print("""
                    endmodule
                    `default_nettype wire
                    """);
        }
        copy("verilog/FlashProgrammerBridge.sv", outputDirectory + "/FlashProgrammerBridge.sv");
        copy("verilog/RandomAccessMemory.sv", outputDirectory + "/RandomAccessMemory.sv");
        copy("verilog/ScramblerUnscrambler.sv", outputDirectory + "/ScramblerUnscrambler.sv");
        copy("verilog/CRC.sv", outputDirectory + "/CRC.sv");
        copy("verilog/Queue.sv", outputDirectory + "/Queue.sv");
        copy("verilog/EthernetPCSAndMAC.sv", outputDirectory + "/EthernetPCSAndMAC.sv");
        copy("verilog/CMSBridgeTransform.sv", outputDirectory + "/CMSBridgeTransform.sv");
        copy("xdc/Top.xdc", outputDirectory + "/Top.xdc");
        CoreModuleGenerator.generateCoreModule(outputDirectory, compilationElements);
        for (Map.Entry<String, Transform> entry : compilationElements.transforms.entrySet()) {
            if ((entry.getValue().body != null && entry.getValue().isInstantiated) ||
                    entry.getValue() == compilationElements.systemArchitecture.hostMessageRouter.resolvedTransform) {
                TransformGenerator.generateTransform(outputDirectory, compilationElements, entry.getKey(),
                        entry.getValue());
            }
        }
    }

    static void include(PrintStream output, String filename) throws IOException {
        try (InputStream is = ResourceAnchor.class.getResourceAsStream(filename)) {
            output.write(is.readAllBytes());
        }
    }

    static void copy(String resourceName, String outputFileName) throws IOException {
        try (PrintStream output = new PrintStream(outputFileName)) {
            include(output, resourceName);
        }
    }

    public static String getAllFiles(CompilationElements architecture) {
        StringBuilder allSourceFiles = new StringBuilder(
                "Top.sv Types.sv EthernetPCSAndMAC.sv CRC.sv ScramblerUnscrambler.sv FlashProgrammerBridge.sv Core.sv RandomAccessMemory.sv HostMessageRouterTransform.sv CMSBridgeTransform.sv Queue.sv");
        for (Map.Entry<String, Transform> entry : architecture.transforms.entrySet()) {
            if (entry.getValue().body != null && entry.getValue().isInstantiated) {
                allSourceFiles.append(' ').append(entry.getKey()).append(".sv");
            }
        }
        return allSourceFiles.toString();
    }

    static int enumerateErrorCodes(boolean includeBasicErrors, BiConsumer<String, Integer> consumer,
                                   CompilationElements compilationElements) {
        int counter = 0;
        for (ErrorCode value : ErrorCode.values()) {
            if (includeBasicErrors) {
                consumer.accept(value.name(), counter);
            }
            counter++;
        }
        for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
            if (entry.getValue().resolvedTransform.errorPort != null) {
                consumer.accept(entry.getKey(), counter++);
            }
        }
        return counter;
    }

    static String getVersionTerminal(VersionTerminal terminal, VariableOrPort variableOrPort) {
        if (terminal instanceof VersionTerminalInputPort) {
            return ((Port) variableOrPort).name;
        } else if (terminal instanceof VersionTerminalBeginningOfCycle) {
            if (variableOrPort instanceof StatementVariableDeclaration) {
                return "Current." + variableOrPort.getName();
            }
            if (variableOrPort instanceof Port) {
                return "0";
            }
        } else if (terminal instanceof VersionTerminalMerged cast) {
            return "merged" + cast.region.suffixForVariables + "_" + cast.statement.suffixForVariables + "_" +
                    variableOrPort.getName();
        } else if (terminal instanceof VersionTerminalAssigned cast) {
            return "assigned" + cast.region.suffixForVariables + "_" + cast.statement.suffixForVariables + "_" +
                    variableOrPort.getName();
        }
        throw new RuntimeException("Unhandled case");
    }
}

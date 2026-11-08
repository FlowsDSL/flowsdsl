// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

`default_nettype none

module RandomAccessMemory
    #(
        parameter VALUE_WIDTH = 9,
        parameter ADDRESS_WIDTH = 12
    ) (
        input wire                              Clock,
        input wire[ADDRESS_WIDTH:0]             ReadRequest,
        output wire[VALUE_WIDTH:0]              ReadResponse,
        input wire[ADDRESS_WIDTH+VALUE_WIDTH:0] WriteRequest
    );

    reg [VALUE_WIDTH-1:0] Data [2**ADDRESS_WIDTH-1:0];
    reg [VALUE_WIDTH:0] ReadResult;

    assign ReadResponse = ReadResult;

    always @(posedge Clock)
    begin
        if (WriteRequest[ADDRESS_WIDTH+VALUE_WIDTH]) begin
            Data[WriteRequest[VALUE_WIDTH+:ADDRESS_WIDTH]] <= WriteRequest[0+:VALUE_WIDTH];
        end
        ReadResult <= {ReadRequest[ADDRESS_WIDTH], Data[ReadRequest[0+:ADDRESS_WIDTH]]};
    end
endmodule

`default_nettype wire

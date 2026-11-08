// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

`default_nettype none

module Queue
    #(
        parameter ELEMENT_SIZE,
        parameter ADDRESS_WIDTH = 10
    )

    (
        input wire Clock,
        input wire SystemReset,
        input wire ErrorResetIn,
        output wire AlmostFull,
        output wire ProducerReady,
        input wire[ELEMENT_SIZE:0] ProducerWord,
        input wire ConsumerReady,
        output wire[ELEMENT_SIZE:0] ConsumerWord,
        output bit Error
    );

typedef struct packed {
    bit[ADDRESS_WIDTH-1:0] ReadPointer;
    bit[ADDRESS_WIDTH-1:0] WritePointer;
    bit[ELEMENT_SIZE-1:0] ReadData;
    bit[ELEMENT_SIZE-1:0] ElementA;
    bit ValidA;
    bit[ELEMENT_SIZE-1:0] ElementB;
    bit ValidB;
    bit[ELEMENT_SIZE-1:0] ElementC;
    bit ValidC;
    bit[1:0] RequestedRead;
    bit Ready;
} State;

State Current, Next, Initial;
logic ReadEnable;
logic WriteEnable;
logic[ELEMENT_SIZE-1:0] ReadData;
logic[ADDRESS_WIDTH-1:0] QueueSize;

assign ProducerReady = Current.Ready;
assign QueueSize = Current.WritePointer-Current.ReadPointer;
assign AlmostFull = QueueSize >= ADDRESS_WIDTH'(-4);

wire Ignored;

RandomAccessMemory #(.VALUE_WIDTH(ELEMENT_SIZE), .ADDRESS_WIDTH(ADDRESS_WIDTH)) Storage (.Clock(Clock),
    .ReadRequest({ReadEnable, Current.ReadPointer}), .ReadResponse({Ignored, ReadData}),
    .WriteRequest({WriteEnable, Current.WritePointer, ProducerWord[0+:ELEMENT_SIZE]}));

always_comb
begin
    Initial = 0;
    Initial.Ready = 1;
    Next = Current;
    Next.ReadData = ReadData;
    Next.Ready = QueueSize < ADDRESS_WIDTH'(-2);
    WriteEnable = 0;
    Error = 0;
    if (ConsumerReady)
    begin
        Next.ElementA = Next.ElementB;
        Next.ElementB = Next.ElementC;
        Next.ValidA = Next.ValidB;
        Next.ValidB = Next.ValidC;
        Next.ValidC = 0;
    end
    if (Current.RequestedRead[1])
    begin
        if (!Next.ValidA)
        begin
            Next.ElementA = Current.ReadData;
            Next.ValidA = 1;
        end
        else if (!Next.ValidB)
        begin
            Next.ElementB = Current.ReadData;
            Next.ValidB = 1;
        end
        else
        begin
            Next.ElementC = Current.ReadData;
            Next.ValidC = 1;
        end
    end
    ReadEnable = (Current.ReadPointer != Current.WritePointer) & (!Next.ValidB | (!Current.RequestedRead[0] & !Next.ValidC));
    if (ProducerWord[ELEMENT_SIZE])
    begin
        if (Current.Ready)
        begin
            if (Current.ReadPointer != Current.WritePointer || Current.RequestedRead[0])
            begin
                WriteEnable = 1;
            end
            else
            begin
                if (!Next.ValidA)
                begin
                    Next.ElementA = ProducerWord[0+:ELEMENT_SIZE];
                    Next.ValidA = 1;
                end
                else if (!Next.ValidB)
                begin
                    Next.ElementB = ProducerWord[0+:ELEMENT_SIZE];
                    Next.ValidB = 1;
                end
                else if (!Next.ValidC)
                begin
                    Next.ElementC = ProducerWord[0+:ELEMENT_SIZE];
                    Next.ValidC = 1;
                end
                else
                begin
                    WriteEnable = 1;
                end
            end
        end
        else
        begin
            Error = 1;
        end
    end
    Next.RequestedRead = {Next.RequestedRead[0], ReadEnable};
    Next.ReadPointer = Current.ReadPointer + ReadEnable;
    Next.WritePointer = Current.WritePointer + WriteEnable;
end
assign ConsumerWord = {Current.ValidA, Current.ElementA};

always_ff @(posedge Clock)
begin
    Current <= (SystemReset | ErrorResetIn) ? Initial : Next;
end

endmodule

`default_nettype wire

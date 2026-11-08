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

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

    void ReceiveMessageFromRequestProcessor(const fpga::HBM28x32ReadResponse& result) override
    {
        printf("Result:");
        for (uint8_t element : result.Value)
        {
            printf(" %02x", element);
        }
        printf("\n");
    }
};

int main()
{
    PrintingListener listener;
    std::unique_ptr<TaskQueue> taskQueue = std::make_unique<TaskQueue>();
    fpga::FpgaIO fpgaIO("/dev/fpga_dma_device", listener, "/tmp", taskQueue.get());
    for (uint8_t i = 9; i <= 16; i++)
    {
        fpgaIO.SendToRequestProcessorInbox(fpga::HostRequest{.Address = i});
    }
    while (true)
    {
        fpgaIO.Poll();
        taskQueue->execute();
    }
}

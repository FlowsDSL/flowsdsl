// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

`default_nettype none

import Types::*;

module Top (
    input wire [15:0] pci_exp_rxn,
    input wire [15:0] pci_exp_rxp,
    output wire [15:0] pci_exp_txn,
    output wire [15:0] pci_exp_txp,
    input wire pcie_mgt_clk_n,
    input wire pcie_mgt_clk_p,
    input wire pcie_perstn,
    input wire[1:0] satellite_gpio,
    input wire satellite_uart_rxd,
    output wire satellite_uart_txd,
    output wire hbm_cattrip,
    input wire SYSCLK2_P,
    input wire SYSCLK2_N,
    input wire SYNCE_CLK_P,
    input wire SYNCE_CLK_N

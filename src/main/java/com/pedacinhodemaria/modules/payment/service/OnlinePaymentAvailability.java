package com.pedacinhodemaria.modules.payment.service;

/** Se a aplicação consegue, neste momento, criar cobranças online válidas para clientes. */
public interface OnlinePaymentAvailability {

    boolean isAvailable();
}

package com.paykavach.sdk;

/** Seven features sent into on-device score. No name, VPA, or account. */
public class PayFeatures {
    public double amount;
    public int newBeneficiary = 1;
    public int timeOfDay = 0;
    public int deviceChange = 0;
    public int locationChange = 0;
    public double pastAvgAmount = 800;
    public int pastFrequency = 5;
}

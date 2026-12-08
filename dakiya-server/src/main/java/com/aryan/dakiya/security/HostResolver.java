package com.aryan.dakiya.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Turns a host name into IP addresses. Replaced by a fake in tests, so tests need no internet. */
@FunctionalInterface
public interface HostResolver {

    InetAddress[] resolve(String host) throws UnknownHostException;

    HostResolver SYSTEM = InetAddress::getAllByName;
}

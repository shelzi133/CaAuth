package z.caAuth.bots;

import javax.net.ssl.HandshakeCompletedListener;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;

public final class SocksSslSocketFactory extends SSLSocketFactory {
    private final Proxy proxy;
    private final SSLSocketFactory delegate;

    public SocksSslSocketFactory(Proxy proxy, SSLSocketFactory delegate) {
        this.proxy = proxy;
        this.delegate = delegate;
    }

    @Override
    public Socket createSocket() {
        return new LazySocksSslSocket(proxy, delegate);
    }

    @Override
    public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
        return delegate.createSocket(socket, host, port, autoClose);
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket socket = createSocket();
        try {
            socket.connect(InetSocketAddress.createUnresolved(host, port));
            return socket;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return createSocket(host, port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        Socket socket = createSocket();
        try {
            socket.connect(new InetSocketAddress(host, port));
            return socket;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
        return createSocket(address, port);
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return delegate.getDefaultCipherSuites();
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return delegate.getSupportedCipherSuites();
    }

    private static final class LazySocksSslSocket extends SSLSocket {
        private final SSLSocketFactory factory;
        private final Proxy proxy;
        private final Object lock = new Object();
        private volatile Socket plain;
        private volatile SSLSocket ssl;
        private volatile boolean closed;
        private int soTimeout;
        private Boolean tcpNoDelay;
        private Boolean keepAlive;
        private SSLParameters pending;
        private String[] pendingProtocols;
        private String[] pendingCipherSuites;
        private Boolean pendingClientMode;
        private Boolean pendingSessionCreation;
        private final java.util.List<HandshakeCompletedListener> pendingListeners = new java.util.ArrayList<>();

        LazySocksSslSocket(Proxy proxy, SSLSocketFactory factory) {
            this.factory = factory;
            this.proxy = proxy;
            this.plain = new Socket(proxy);
        }

        private Socket current() {
            SSLSocket s = ssl;
            return s != null ? s : plain;
        }

        private SSLSocket requireSsl() {
            SSLSocket s = ssl;
            if (s == null) {
                throw new IllegalStateException("Socket is not connected");
            }
            return s;
        }

        @Override
        public void connect(SocketAddress endpoint) throws IOException {
            connect(endpoint, 0);
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            InetSocketAddress address = (InetSocketAddress) endpoint;
            String host = address.getHostString();
            InetSocketAddress target = InetSocketAddress.createUnresolved(host, address.getPort());
            Socket activePlain;
            synchronized (lock) {
                if (closed) {
                    throw new IOException("Socket is closed");
                }
                activePlain = plain;
            }
            try {
                activePlain.connect(target, timeout);
            } catch (IOException e) {
                if (address.isUnresolved()) {
                    throw e;
                }
                try {
                    activePlain.close();
                } catch (IOException ignored) {
                }
                Socket retry = new Socket(proxy);
                applyPlainOptions(retry);
                synchronized (lock) {
                    if (closed) {
                        retry.close();
                        throw new IOException("Socket is closed");
                    }
                    plain = retry;
                    activePlain = retry;
                }
                activePlain.connect(address, timeout);
            }

            SSLSocket created;
            try {
                created = (SSLSocket) factory.createSocket(activePlain, host, address.getPort(), true);
                created.setSoTimeout(soTimeout);
                if (tcpNoDelay != null) created.setTcpNoDelay(tcpNoDelay);
                if (keepAlive != null) created.setKeepAlive(keepAlive);
                if (pendingClientMode != null) created.setUseClientMode(pendingClientMode);
                if (pendingSessionCreation != null) created.setEnableSessionCreation(pendingSessionCreation);
                if (pendingCipherSuites != null) created.setEnabledCipherSuites(pendingCipherSuites);
                if (pendingProtocols != null) created.setEnabledProtocols(pendingProtocols);
                if (pending != null) {
                    SSLParameters merged = created.getSSLParameters();
                    if (pending.getServerNames() != null) merged.setServerNames(pending.getServerNames());
                    if (pending.getEndpointIdentificationAlgorithm() != null) {
                        merged.setEndpointIdentificationAlgorithm(pending.getEndpointIdentificationAlgorithm());
                    }
                    if (pending.getApplicationProtocols() != null && pending.getApplicationProtocols().length > 0) {
                        merged.setApplicationProtocols(pending.getApplicationProtocols());
                    }
                    if (pending.getProtocols() != null) merged.setProtocols(pending.getProtocols());
                    if (pending.getCipherSuites() != null) merged.setCipherSuites(pending.getCipherSuites());
                    created.setSSLParameters(merged);
                }
                for (HandshakeCompletedListener listener : pendingListeners) {
                    created.addHandshakeCompletedListener(listener);
                }
                pendingListeners.clear();
            } catch (IOException | RuntimeException e) {
                try {
                    activePlain.close();
                } catch (IOException ignored) {
                }
                throw e;
            }

            synchronized (lock) {
                if (closed) {
                    created.close();
                    throw new IOException("Socket is closed");
                }
                ssl = created;
            }
        }

        private void applyPlainOptions(Socket socket) {
            try {
                if (soTimeout > 0) socket.setSoTimeout(soTimeout);
                if (tcpNoDelay != null) socket.setTcpNoDelay(tcpNoDelay);
                if (keepAlive != null) socket.setKeepAlive(keepAlive);
            } catch (java.net.SocketException ignored) {
            }
        }

        @Override
        public void startHandshake() throws IOException {
            requireSsl().startHandshake();
        }

        @Override
        public SSLSession getSession() {
            return requireSsl().getSession();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return current().getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return current().getOutputStream();
        }

        @Override
        public void setSoTimeout(int timeout) throws java.net.SocketException {
            soTimeout = timeout;
            current().setSoTimeout(timeout);
        }

        @Override
        public int getSoTimeout() throws java.net.SocketException {
            return current().getSoTimeout();
        }

        @Override
        public void setTcpNoDelay(boolean on) throws java.net.SocketException {
            tcpNoDelay = on;
            current().setTcpNoDelay(on);
        }

        @Override
        public boolean getTcpNoDelay() throws java.net.SocketException {
            return current().getTcpNoDelay();
        }

        @Override
        public void setKeepAlive(boolean on) throws java.net.SocketException {
            keepAlive = on;
            current().setKeepAlive(on);
        }

        @Override
        public boolean getKeepAlive() throws java.net.SocketException {
            return current().getKeepAlive();
        }

        @Override
        public boolean isConnected() {
            return current().isConnected();
        }

        @Override
        public boolean isClosed() {
            return closed || current().isClosed();
        }

        @Override
        public boolean isBound() {
            return current().isBound();
        }

        @Override
        public InetAddress getInetAddress() {
            return current().getInetAddress();
        }

        @Override
        public int getPort() {
            return current().getPort();
        }

        @Override
        public void close() throws IOException {
            SSLSocket s;
            Socket p;
            synchronized (lock) {
                closed = true;
                s = ssl;
                p = plain;
            }
            IOException first = null;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException e) {
                    first = e;
                }
            }
            if (p != null) {
                try {
                    p.close();
                } catch (IOException e) {
                    if (first == null) first = e;
                }
            }
            if (first != null) {
                throw first;
            }
        }

        @Override
        public void shutdownInput() throws IOException {
            current().shutdownInput();
        }

        @Override
        public void shutdownOutput() throws IOException {
            current().shutdownOutput();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return factory.getSupportedCipherSuites();
        }

        @Override
        public SSLParameters getSSLParameters() {
            SSLSocket s = ssl;
            if (s != null) {
                return s.getSSLParameters();
            }
            return pending != null ? pending : new SSLParameters(factory.getDefaultCipherSuites());
        }

        @Override
        public void setSSLParameters(SSLParameters params) {
            SSLSocket s = ssl;
            if (s != null) {
                s.setSSLParameters(params);
            } else {
                pending = params;
            }
        }

        @Override
        public String[] getEnabledCipherSuites() {
            SSLSocket s = ssl;
            if (s != null) return s.getEnabledCipherSuites();
            return pendingCipherSuites != null ? pendingCipherSuites.clone() : factory.getDefaultCipherSuites();
        }

        @Override
        public void setEnabledCipherSuites(String[] suites) {
            SSLSocket s = ssl;
            if (s != null) {
                s.setEnabledCipherSuites(suites);
            } else {
                pendingCipherSuites = suites == null ? null : suites.clone();
            }
        }

        @Override
        public String[] getSupportedProtocols() {
            SSLSocket s = ssl;
            return s != null ? s.getSupportedProtocols() : new String[]{"TLSv1.3", "TLSv1.2"};
        }

        @Override
        public String[] getEnabledProtocols() {
            SSLSocket s = ssl;
            if (s != null) return s.getEnabledProtocols();
            return pendingProtocols != null ? pendingProtocols.clone() : new String[]{"TLSv1.3", "TLSv1.2"};
        }

        @Override
        public void setEnabledProtocols(String[] protocols) {
            SSLSocket s = ssl;
            if (s != null) {
                s.setEnabledProtocols(protocols);
            } else {
                pendingProtocols = protocols == null ? null : protocols.clone();
            }
        }

        @Override
        public void addHandshakeCompletedListener(HandshakeCompletedListener listener) {
            SSLSocket s = ssl;
            if (s != null) {
                s.addHandshakeCompletedListener(listener);
            } else if (listener != null) {
                synchronized (lock) {
                    pendingListeners.add(listener);
                }
            }
        }

        @Override
        public void removeHandshakeCompletedListener(HandshakeCompletedListener listener) {
            SSLSocket s = ssl;
            if (s != null) {
                s.removeHandshakeCompletedListener(listener);
            } else {
                synchronized (lock) {
                    pendingListeners.remove(listener);
                }
            }
        }

        @Override
        public void setUseClientMode(boolean mode) {
            SSLSocket s = ssl;
            if (s != null) {
                s.setUseClientMode(mode);
            } else {
                pendingClientMode = mode;
            }
        }

        @Override
        public boolean getUseClientMode() {
            SSLSocket s = ssl;
            return s != null ? s.getUseClientMode() : (pendingClientMode == null || pendingClientMode);
        }

        @Override
        public void setNeedClientAuth(boolean need) {
        }

        @Override
        public boolean getNeedClientAuth() {
            return false;
        }

        @Override
        public void setWantClientAuth(boolean want) {
        }

        @Override
        public boolean getWantClientAuth() {
            return false;
        }

        @Override
        public void setEnableSessionCreation(boolean flag) {
            SSLSocket s = ssl;
            if (s != null) {
                s.setEnableSessionCreation(flag);
            } else {
                pendingSessionCreation = flag;
            }
        }

        @Override
        public boolean getEnableSessionCreation() {
            SSLSocket s = ssl;
            return s != null ? s.getEnableSessionCreation() : (pendingSessionCreation == null || pendingSessionCreation);
        }
    }
}

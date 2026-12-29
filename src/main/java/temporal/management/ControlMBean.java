package temporal.management;

public interface ControlMBean {
    String getConfiguration();
    long getVersion();
    String[] getSupportedAttributes();
    String getStatistics();
    void validate(String json) throws Exception;
    void replace(String json) throws Exception;
}

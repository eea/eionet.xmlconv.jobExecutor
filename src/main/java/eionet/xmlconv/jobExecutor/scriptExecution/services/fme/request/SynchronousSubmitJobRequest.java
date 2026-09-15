package eionet.xmlconv.jobExecutor.scriptExecution.services.fme.request;


import eionet.xmlconv.jobExecutor.Properties;
import org.json.JSONObject;

public class SynchronousSubmitJobRequest extends SubmitJobRequest {

    private String xmlSourceFile;
    private String folderName;
    private String scriptSource;

    private String fmeResultFolderProperty = Properties.fmeResultFolder;

    public SynchronousSubmitJobRequest(String xmlSourceFile, String folderName, String scriptSource) {
        super(xmlSourceFile);
        this.xmlSourceFile = xmlSourceFile;
        this.folderName = folderName;
        this.scriptSource = scriptSource;
    }

    @Override
    public String buildBody() {
        JSONObject result = new JSONObject();

        String[] paths = scriptSource.split("/");
        String repository = paths[paths.length - 2];
        String workspace = paths[paths.length - 1];

        // sanitize workspace e.g. for situations like WFD2022_GML_ImportAndChecks_Multiple.fmw?file=PAP
        String sanitizedWorkspace = workspace.contains("?")
                ? workspace.substring(0, workspace.indexOf("?"))
                : workspace;

        result.put("repository", repository);
        result.put("workspace", sanitizedWorkspace);

        JSONObject publishedParameters = new JSONObject();
        publishedParameters.put(FOLDER_VALUE, this.fmeResultFolderProperty + "/" +folderName);
        publishedParameters.put(ENVELOPE_VALUE_PARAM, xmlSourceFile);
        result.put("publishedParameters", publishedParameters);
        return  result.toString();




    }

}

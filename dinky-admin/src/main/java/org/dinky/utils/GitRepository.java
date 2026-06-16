/*
 *
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */

package org.dinky.utils;

import org.dinky.data.dto.GitProjectDTO;
import org.dinky.data.exception.DinkyException;
import org.dinky.function.constant.PathConstant;

import java.io.File;
import java.io.StringWriter;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.LsRemoteCommand;
import org.eclipse.jgit.api.PullCommand;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TextProgressMonitor;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.JschConfigSessionFactory;
import org.eclipse.jgit.transport.OpenSshConfig;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.SshTransport;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.util.FS;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.ReUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpUtil;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * @author ZackYoung
 * @since 0.8.0
 */
@AllArgsConstructor
@Slf4j
public class GitRepository {
    private static final String BRANCH_PREFIX = "refs/heads/";
    /** 匹配 ssh格式 git 地址 */
    private static final String SSH_REGEX = "^(ssh://.+|[\\w.-]+@[\\w.-]+:.+)$";

    private static final Pattern CHANGE_ID_PATTERN = Pattern.compile("(?im)^Change-Id:\\s*I[0-9a-f]{40}\\s*$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private String url;
    private String username;
    private String password;
    private String privateKey;

    public GitRepository(GitProjectDTO gitProjectDTO) {
        this.url = gitProjectDTO.getUrl();
        this.username = gitProjectDTO.getUsername();
        this.password = gitProjectDTO.getPassword();
        this.privateKey = gitProjectDTO.getPrivateKey();
    }

    public File cloneAndPull(String projectName, String branch) {
        return cloneAndPull(projectName, branch, null, null);
    }

    public File cloneAndPull(String projectName, String branch, File logFile, Consumer<String> consumer) {
        List<String> branchList = getBranchList();
        if (!branchList.contains(branch)) {
            throw new DinkyException(
                    StrUtil.format("Branch: {} does not exist, optional branch is: {}", branch, branchList));
        }

        File targetFile = getProjectDir(projectName);
        FileUtil.mkdir(targetFile);
        File writeFile = new File(targetFile, branch);

        try {

            CloneCommand cloneCommand =
                    Git.cloneRepository().setURI(url).setBranch(branch).setDirectory(writeFile);
            initCommand(cloneCommand);

            if (writeFile.exists()) {
                FileRepositoryBuilder builder = new FileRepositoryBuilder();
                Repository repository = builder.setGitDir(
                                new File(writeFile.getAbsolutePath() + File.separator + ".git"))
                        .readEnvironment()
                        .findGitDir()
                        .build();
                try (Git git = new Git(repository)) {
                    PullCommand pullCommand = git.pull().setProgressMonitor(new TextProgressMonitor(new StringWriter() {
                        @Override
                        public void write(String str) {
                            if (logFile != null) {
                                FileUtil.appendUtf8String(str, logFile);
                            }
                            if (consumer != null) {
                                consumer.accept(str);
                            }
                            log.info(str);
                            super.write(str);
                        }
                    }));
                    initCommand(pullCommand);
                    pullCommand.call();
                }

            } else {
                cloneCommand.call().close();
            }
            return writeFile;
        } catch (Exception e) {
            log.error("", e);
            throw new DinkyException(e);
        }
    }

    /**
     * Push local Git project changes to Gerrit review refs.
     *
     * @param projectName project name
     * @param branch target branch
     * @param commitMessage commit message
     * @param topic Gerrit topic
     * @return push result message
     */
    public String pushToGerrit(String projectName, String branch, String commitMessage, String topic) {
        File projectDir = getProjectWorkDir(projectName, branch);
        if (!FileUtil.exist(projectDir)) {
            cloneAndPull(projectName, branch);
        }

        try (Git git = Git.open(projectDir)) {
            git.add().addFilepattern(".").call();
            git.add().setUpdate(true).addFilepattern(".").call();

            Status status = git.status().call();
            if (isClean(status)) {
                throw new DinkyException("No changes to push to Gerrit.");
            }

            String message = appendChangeId(
                    StrUtil.blankToDefault(commitMessage, StrUtil.format("Dinky auto upload: {}", projectName)));
            git.commit().setMessage(message).call();

            PushCommand pushCommand = git.push().setRemote("origin");
            initCommand(pushCommand);
            pushCommand.setRefSpecs(new RefSpec(StrUtil.format("HEAD:{}", getGerritReviewRef(branch, topic))));

            StringBuilder resultMessage = new StringBuilder();
            Iterable<PushResult> pushResults = pushCommand.call();
            for (PushResult pushResult : pushResults) {
                Iterator<RemoteRefUpdate> iterator =
                        pushResult.getRemoteUpdates().iterator();
                while (iterator.hasNext()) {
                    RemoteRefUpdate update = iterator.next();
                    if (!isPushSuccess(update)) {
                        throw new DinkyException(StrUtil.format(
                                "Push to Gerrit failed. ref: {}, status: {}, message: {}",
                                update.getRemoteName(),
                                update.getStatus(),
                                update.getMessage()));
                    }
                    resultMessage
                            .append(update.getRemoteName())
                            .append(" ")
                            .append(update.getStatus())
                            .append(StrUtil.blankToDefault(update.getMessage(), ""))
                            .append("\n");
                }
            }
            return resultMessage.toString();
        } catch (Exception e) {
            log.error("Push git project to Gerrit failed.", e);
            throw new DinkyException(e);
        }
    }

    public static File getProjectDir(String projectName) {
        return FileUtil.file(PathConstant.TMP_PATH, "git", projectName);
    }

    public static File getProjectWorkDir(String projectName, String branch) {
        return FileUtil.file(getProjectDir(projectName), branch);
    }

    public static File getProjectBuildDir(String projectName) {
        return FileUtil.file(PathConstant.TMP_PATH, "git_build", projectName);
    }

    private static boolean isClean(Status status) {
        return status.getAdded().isEmpty()
                && status.getChanged().isEmpty()
                && status.getRemoved().isEmpty()
                && status.getMissing().isEmpty()
                && status.getModified().isEmpty()
                && status.getUntracked().isEmpty()
                && status.getUntrackedFolders().isEmpty()
                && status.getConflicting().isEmpty();
    }

    private static boolean isPushSuccess(RemoteRefUpdate update) {
        return RemoteRefUpdate.Status.OK.equals(update.getStatus())
                || RemoteRefUpdate.Status.UP_TO_DATE.equals(update.getStatus());
    }

    private static String appendChangeId(String commitMessage) {
        if (CHANGE_ID_PATTERN.matcher(commitMessage).find()) {
            return commitMessage;
        }

        String message = StrUtil.trimEnd(commitMessage);
        return message + "\n\nChange-Id: I" + generateChangeId();
    }

    private static String generateChangeId() {
        byte[] bytes = new byte[20];
        SECURE_RANDOM.nextBytes(bytes);
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            builder.append(String.format("%02x", b & 0xff));
        }
        return builder.toString();
    }

    private static String getGerritReviewRef(String branch, String topic) {
        String reviewRef = "refs/for/" + branch;
        if (StrUtil.isBlank(topic)) {
            return reviewRef;
        }
        try {
            return reviewRef + "%topic=" + URLEncoder.encode(topic, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new DinkyException(e);
        }
    }

    /**
     * 获取分支列表（提供拼音排序）
     *
     * @return {@link List}<{@link String}>
     */
    public List<String> getBranchList() {
        List<String> branchList = new ArrayList<>();

        LsRemoteCommand lsRemoteCommand = initCommand(Git.lsRemoteRepository().setRemote(url));
        try {
            lsRemoteCommand.call().forEach(x -> {
                if (StrUtil.contains(x.getName(), BRANCH_PREFIX)) {
                    branchList.add(StrUtil.removePrefix(x.getName(), BRANCH_PREFIX));
                }
            });
        } catch (GitAPIException e) {
            throw new RuntimeException(e);
        }
        return CollUtil.reverse(CollUtil.sortByPinyin(branchList));
    }

    private static TransportConfigCallback getTransportConfigCallback(String sshKey, String password) {
        JschConfigSessionFactory jschConfigSessionFactory = new JschConfigSessionFactory() {
            @Override
            protected void configure(OpenSshConfig.Host host, Session session) {
                session.setConfig("StrictHostKeyChecking", "no");
            }

            @Override
            protected JSch createDefaultJSch(FS fs) throws JSchException {
                JSch defaultJSch = super.createDefaultJSch(fs);
                // 配置 ssh key
                defaultJSch.addIdentity(sshKey, sshKey + ".pub", StrUtil.bytes(password));
                return defaultJSch;
            }
        };
        return transport -> {
            SshTransport sshTransport = (SshTransport) transport;
            sshTransport.setSshSessionFactory(jschConfigSessionFactory);
        };
    }

    /**
     * 初始化git指令，设置账密信息
     *
     * @param command 命令
     * @return command
     */
    private <T extends TransportCommand<T, ?>> T initCommand(T command) {
        if (isSshGitUrl(url)) {
            Assert.notBlank(privateKey, "The private key address cannot be empty.");
            Assert.isTrue(FileUtil.exist(privateKey), "The private key address does not exist.");

            TransportConfigCallback sshSessionFactory = getTransportConfigCallback(privateKey, password);
            command.setTransportConfigCallback(sshSessionFactory);
            return command;
        } else if (HttpUtil.isHttp(url) || HttpUtil.isHttps(url)) {
            if (StrUtil.isAllNotBlank(username, password)) {
                command.setCredentialsProvider(new UsernamePasswordCredentialsProvider(username, password));
                return command;
            }
        } else {
            throw new UnsupportedOperationException(
                    "This format is not supported. Specify as http, git. your url is -> " + url);
        }
        return command;
    }

    /**
     * 判断是否为ssh格式的git地址
     *
     * @param url git地址
     * @return true表示是ssh格式的git地址，false表示不是ssh格式的git地址
     */
    public static boolean isSshGitUrl(String url) {
        return ReUtil.isMatch(SSH_REGEX, url);
    }
}

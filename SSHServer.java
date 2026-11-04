import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.mina.MinaServiceFactoryFactory;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.password.PasswordAuthenticator;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.config.keys.AuthorizedKeysAuthenticator;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
public class SSHServer {

    public static void main(String[] args) throws IOException {

    	// 環境変数フォルダ
    	String environmentFile = "environment";
        String currentDir = System.getProperty("user.dir");
        String environmentFileDir = currentDir + "\\" + "environment";
        Path environment = Paths.get(environmentFileDir, environmentFile);
        SSHServer app = new SSHServer();
        Map<String,String> conDBItem = app.environmentFolder(environmentFileDir,environment);
        
        // DB接続
        String conDB = app.setupDB(conDBItem);
        
        // ドライバーの読み込み
        try {
			Class.forName("com.microsoft.sqlserver.jdbc.SQLServerDriver");
		} catch (ClassNotFoundException e) {
			e.printStackTrace();
		}
        
        SshServer sshd = SshServer.setUpDefaultServer();
        // MINAを明示的に指定
        sshd.setIoServiceFactoryFactory(
            new MinaServiceFactoryFactory()
        );

        // IPv4の全インターフェースで待ち受ける
        sshd.setHost("127.0.0.1");
        
        // SSHポート番号
        sshd.setPort(2222);
        
        // 2段階認証の優先順位指定
        CoreModuleProperties.AUTH_METHODS.set(
        	sshd,
        	"publickey,password"
        );
        
        // 公開鍵認証
        String authDir = System.getProperty("user.dir");
        String authDirPath = authDir + "\\" + "keysServer" + "\\" + "authorized_keys";
        sshd.setPublickeyAuthenticator(
            new AuthorizedKeysAuthenticator(
                Paths.get(authDirPath)
            )
        );
        
        // サーバー自身のホスト鍵
        String serDir = System.getProperty("user.dir");
        String cerDirPath = serDir + "\\" + "keys" + "\\" + "hostkey.ser";
        sshd.setKeyPairProvider(
            new SimpleGeneratorHostKeyProvider(
                Paths.get(cerDirPath)
            )
        );
        
        // パスワード認証
        Map<String,String> map = new HashMap<String,String>();
        sshd.setPasswordAuthenticator(
            new PasswordAuthenticator() {
                @Override
                public boolean authenticate(
                    String inUser,
                    String inPassword,
                    org.apache.sshd.server.session.ServerSession session) {
                	// DB接続
                    String sqlInputFile = "password.sql";
                    String inputFileDir = currentDir + "\\" + "sqlInput";
                    Path sqlInputPath = Paths.get(inputFileDir, sqlInputFile);
                    map.put("user", inUser);
                    List<Object> itemObj = app.execDB(conDB, sqlInputPath,map,"SELECT");
                    Object item = itemObj.getFirst();
        			List<?> itemList = (List<?>) item;
        			String[] str = itemList.stream()
        			        .map(String.class::cast)
        			        .toArray(String[]::new);
                    if (str[0].equals(inUser)
                            && str[1].equals(inPassword)) {
                        return true;
                    }

                    return false;
                }
            }
        );
        
        // ランダムな共通鍵を作成する
        KeyGenerator keyGenerator = null;
        String encodedKey = null;
        SecretKey secretKey = null;
		try {
			keyGenerator = KeyGenerator.getInstance("AES");
			keyGenerator.init(256);
			secretKey = keyGenerator.generateKey();
		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		}
		
		// UUIDを生成
		UUID uuid = UUID.randomUUID();
		
		// 文字列を暗号化する
	    String plainText = uuid.toString();
	    System.out.println("暗号前：" + plainText);
	    byte[] encryptedBytes;
		try {
			Cipher cipher = Cipher.getInstance("AES");
		    cipher.init(Cipher.ENCRYPT_MODE, secretKey);
			encryptedBytes = cipher.doFinal(
			    plainText.getBytes(StandardCharsets.UTF_8)
			);
			encodedKey = Base64.getEncoder().encodeToString(encryptedBytes);
			System.out.println("暗号化：" + encodedKey);
		} catch (Exception e) {
			e.printStackTrace();
		}
		
		// DB接続
        String insertFile = "insertUUID.sql";
        String insertFileDir = currentDir + "\\" + "sqlInput";
        Path insertInputPath = Paths.get(insertFileDir, insertFile);
        Map<String,String> mapInsert = new HashMap<String,String>();
        mapInsert.put("user", map.get("user"));
        mapInsert.put("keyUUID", plainText);
        List<Object> itemObj = new ArrayList<Object>();
        if (mapInsert.get("user") != null) {
        	itemObj = app.execDB(conDB, insertInputPath,mapInsert,"INSERT");
        }
       
        
		// 復号
		byte[] decryptedBytes;
		String reStr = "";
	    try {
	    	String encryptedText = encodedKey;
			Cipher cia = Cipher.getInstance("AES");
			cia.init(Cipher.DECRYPT_MODE, secretKey);
		    byte[] reBytes = Base64.getDecoder().decode(encryptedText);
		    decryptedBytes = cia.doFinal(reBytes);
		    reStr = new String(decryptedBytes, StandardCharsets.UTF_8);
		    System.out.println("復号化：" + reStr);
		} catch (Exception e) {
			e.printStackTrace();
		}
	    
	    
        
        // コマンド実行時のレスポンス処理
        sshd.setShellFactory(channel -> new Command() {

            private OutputStream out;
            private OutputStream err;
            private InputStream in;
            private ExitCallback callback;

            @Override
            public void setInputStream(InputStream in) {
                this.in = in;
            }

            @Override
            public void setOutputStream(OutputStream out) {
                this.out = out;
            }

            @Override
            public void setErrorStream(OutputStream err) {
                this.err = err;
            }

            @Override
            public void setExitCallback(ExitCallback callback) {
                this.callback = callback;
            }

            @Override
            public void start(ChannelSession channel, Environment env)
                    throws IOException {

                // SSHクライアントにレスポンスを送信
                String response = "Hello from SSH Server!\r\n";
                
                out.write(response.getBytes(StandardCharsets.UTF_8));
                out.flush();
                callback.onExit(0);
            }

            @Override
            public void destroy(ChannelSession channel) throws Exception {
            }
        });
        
        // SSHサーバー起動
        sshd.start();
        
        // 起動ポートを表示
        Set<SocketAddress> item = sshd.getBoundAddresses();
        for(SocketAddress val : item) {
        	String ipPort = val.toString();
        	ipPort = ipPort.replace("/", "");
        	System.out.println(ipPort);
        }

    }
    
    
    // DB接続セットアップ
    private String setupDB(Map<String,String> conDBItem) {
    	String DB_SERVER_NAME = conDBItem.get("DB_SERVER_NAME");
    	String DB_SERVER_PORT = conDBItem.get("DB_SERVER_PORT");
    	String DB = conDBItem.get("DB");
    	String DB_USER = conDBItem.get("DB_USER");
    	String DB_PASSWORD = conDBItem.get("DB_PASSWORD");
    	
    	String conDB = 
                "jdbc:sqlserver://" + DB_SERVER_NAME + ":" + DB_SERVER_PORT + ";" +
                "databaseName=" + DB + ";" +
                "user=" + DB_USER + ";" +
                "password=" + DB_PASSWORD + ";" +
                "encrypt=true;" +
                "trustServerCertificate=true;";
    	
    	return conDB;
    	
    }
    
    // environmentを取得
    private Map<String,String> environmentFolder(String targetDirPath, Path targetFile) {
    	// 対象の存在チェック
        File targetDir = new File(targetDirPath);
        Path fileFolderDir = Paths.get(targetDir.getPath());
        
        // 戻り値
        Map<String,String> keyMap = null;
        if (Files.exists(fileFolderDir) && Files.isDirectory(fileFolderDir)) {
        	
        	try {
				List<String> lines = Files.readAllLines(targetFile);
				keyMap = new HashMap<String,String>();
				for (String item : lines) {
					String[] parts = item.split("=", 2);
					
					// 空白除去
					String key = "";
					String value = "";
					for(int i = 0;i < parts.length;i++) {
						if(i == 0) {
							key = parts[i].trim();
						}
						
						if(i == 1) {
							value = parts[i].trim();
						}
					}
					
					keyMap.put(key, value);
				}
			} catch (IOException e) {
				e.printStackTrace();
			}
        	
        }
        
        return keyMap;
    	
    }
    
    // 取得フォルダ
    private List<Object> execDB(String conDB, Path inputSqlPath,Map<String,String> str, String flag) {
    	
    	List<Object> parentList = null;
    	List<String> header = null;
    	
		try (Connection con = DriverManager.getConnection(conDB);
				Statement stmt = con.createStatement();) {
		    
			System.out.println("DB接続に成功しました");
			String sqlContent = Files.readString(inputSqlPath, StandardCharsets.UTF_8);
			
			// SQL置換
			if ("SELECT".equals(flag)) {
				sqlContent = sqlContent.replaceAll("#user", "'" + str.get("user") + "'");
			}
			if ("INSERT".equals(flag)) {
				sqlContent = sqlContent.replaceAll("#user", "'" + str.get("user") + "'");
				sqlContent = sqlContent.replaceAll("#keyUUID", "'" + str.get("keyUUID") + "'");
			}
			

			try (ResultSet rs = stmt.executeQuery(sqlContent)) {
				
				// 取得カラムヘッダー数
				ResultSetMetaData metaData = rs.getMetaData();
				int colCount = metaData.getColumnCount();
				header = new ArrayList<String>();
				for (int i=1; i <= colCount; i++) {
				    String colLabel = metaData.getColumnLabel(i);
				    header.add(colLabel);
				}
				
				List<Object> obj = new ArrayList<Object>();
				parentList = new ArrayList<Object>();
				while (rs.next()) {
					// 1レコードを取得
					for (int headerCnt=0; headerCnt < colCount; headerCnt++) { 
						obj.add(rs.getObject(header.get(headerCnt)));
					}
					parentList.add(obj);
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
		// 末尾にヘッダー情報
		parentList.add(header);
		
		return parentList;
		
    }
    
}
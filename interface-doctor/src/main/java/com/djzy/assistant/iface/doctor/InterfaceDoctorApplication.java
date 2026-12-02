package com.djzy.assistant.iface.doctor;

import com.djzy.assistant.iface.doctor.config.DoctorInterfaceProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 医生域接口服务：真正接触业务数据的服务（§18.4.5）。
 *
 * <p>信任边界（§20.1）：只接受来自网关的连接且必须验签；验签通过后**直接使用**网关下发的 userId，
 * 不重解析身份、不重新判定用户角色授权、不回查网关。
 *
 * <p>数据可见范围不在网关配置或下发；真实业务接口须基于登录人与业务规则自行推导。
 * 当前医生演示接口尚未实现范围过滤，按项目要求暂不改造。
 *
 * <p>启动时扫描路由及注解生成目录，校验验签边界，为新编码建立不含授权的身份记录。
 */
@SpringBootApplication
@EnableConfigurationProperties(DoctorInterfaceProperties.class)
public class InterfaceDoctorApplication {

    public static void main(String[] args) {
        SpringApplication.run(InterfaceDoctorApplication.class, args);
    }
}

/**
 * 
 * =====================================================================
 *   This file is part of JSatTrak.
 *
 *   Copyright 2007-2013 Shawn E. Gano
 *   
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *   
 *       http://www.apache.org/licenses/LICENSE-2.0
 *   
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 * =====================================================================
 * 
 * 
 */
package jsattrak.about;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.Timer;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

/*
 * AboutDialog.java
 *
 * Created on December 13, 2006, 12:59 PM
 * @author Shawn Gano
 */
public class AboutDialog extends JDialog implements FadeListener {
    private JComponent contentPane;
    // private LoginTextField loginField;
    // private PasswordTextField passwordField;
    private Timer animation;
    private FadingPanel glassPane;

    /** Creates a new instance of AboutDialog */
    public AboutDialog(String version, JFrame parent, String jsatTrakVersion, String wwjVersion, String orekitVersion) {
        super(parent, true);

        glassPane = new FadingPanel(this);
        setGlassPane(glassPane);

        buildContentPane();
        addContents(version, jsatTrakVersion, wwjVersion, orekitVersion);
        startAnimation();

        setSize(new Dimension(580, 395));
        setResizable(false);
        setLocationRelativeTo(parent);

    } // AboutDialog

    private void buildContentPane() {
        contentPane = new CurvesPanel();
        contentPane.setLayout(new BorderLayout());
        setContentPane(contentPane);
    } // buildContentPane

    private void addContents(String version, String jsatTrakVersion, String wwjVersion, String orekitVersion) {
        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setBorder(BorderFactory.createEmptyBorder(22, 30, 22, 30));
        form.setOpaque(false);

        // Header: app logo + title / subtitle / version
        JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.X_AXIS));
        headerPanel.setOpaque(false);
        headerPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel icon = new JLabel(new ImageIcon(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/logo/JOreSatTrak_logo_64.png"))));
        icon.setAlignmentY(Component.CENTER_ALIGNMENT);
        headerPanel.add(icon);
        headerPanel.add(Box.createHorizontalStrut(18));

        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);
        titleBox.setAlignmentY(Component.CENTER_ALIGNMENT);

        JLabel title = new JLabel("JOreSatTrak");
        title.setFont(new Font("Arial", Font.BOLD, 24));
        title.setForeground(Color.BLACK);
        titleBox.add(title);

        JLabel subtitle = new JLabel("Satellite Tracker & Awareness Tool");
        subtitle.setFont(new Font("Arial", Font.PLAIN, 13));
        subtitle.setForeground(Color.BLACK);
        titleBox.add(subtitle);

        titleBox.add(Box.createVerticalStrut(4));

        JLabel verText = new JLabel(version);
        verText.setFont(new Font("Arial", Font.BOLD, 12));
        verText.setForeground(Color.BLACK);
        titleBox.add(verText);

        headerPanel.add(titleBox);
        form.add(headerPanel);
        form.add(Box.createVerticalStrut(16));

        // Attribution
        JLabel mainText = new JLabel(
                "     JOreSatTrak is an independent fork and evolution of the JSatTrak application.");
        mainText.setForeground(Color.BLACK);
        mainText.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(mainText);
        form.add(Box.createVerticalStrut(6));

        JLabel mainText2 = new JLabel(
                "Original JSatTrak was created and developed by: Shawn E. Gano  (shawn@gano.name)");
        mainText2.setForeground(Color.BLACK);
        mainText2.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(mainText2);
        form.add(Box.createVerticalStrut(3));

        JLabel mainText3 = new JLabel(
                "JOreSatTrak is developed and evolved by: Fernando Félix-Redondo (ffelixr@gmail.com)");
        mainText3.setForeground(Color.BLACK);
        mainText3.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(mainText3);
        form.add(Box.createVerticalStrut(18));

        // Dependencies & License row
        JPanel footerPanel = new JPanel(new BorderLayout(20, 0));
        footerPanel.setOpaque(false);
        footerPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        footerPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 150));

        JLabel glpLogo = new JLabel(
                new ImageIcon(Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/lgplv3-88x31.png"))));
        glpLogo.setVerticalAlignment(JLabel.CENTER);
        footerPanel.add(glpLogo, BorderLayout.WEST);

        JPanel depsPanel = new JPanel();
        depsPanel.setLayout(new BoxLayout(depsPanel, BoxLayout.Y_AXIS));
        depsPanel.setOpaque(false);

        JLabel depsHeader = new JLabel("Key Dependencies:");
        depsHeader.setFont(new Font("Arial", Font.BOLD, 12));
        depsHeader.setForeground(Color.BLACK);
        depsHeader.setAlignmentX(Component.LEFT_ALIGNMENT);
        depsPanel.add(depsHeader);
        depsPanel.add(Box.createVerticalStrut(4));

        // Original JSatTrak dependency row
        ImageIcon jsatTrakIcon = new ImageIcon(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/images/JSatTrakLogo_32.png")));
        depsPanel.add(createDependencyRow(jsatTrakIcon, jsatTrakVersion));

        // WorldWind dependency row
        ImageIcon wwjIcon = new ImageIcon(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/images/32x32-icon-nasa.png")));
        depsPanel.add(createDependencyRow(wwjIcon, wwjVersion));

        // Orekit dependency row
        Image orekitImg = new ImageIcon(getClass().getResource("/images/orekit-logo.png"))
                .getImage()
                .getScaledInstance(58, 28, Image.SCALE_SMOOTH);
        depsPanel.add(createDependencyRow(new ImageIcon(orekitImg), orekitVersion));

        footerPanel.add(depsPanel, BorderLayout.CENTER);
        form.add(footerPanel);

        contentPane.add(form, BorderLayout.CENTER);
    } // addContents

    private JPanel createDependencyRow(ImageIcon icon, String labelText) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel iconLabel = new JLabel(icon, SwingConstants.CENTER);
        iconLabel.setPreferredSize(new Dimension(60, 32));

        JLabel textLabel = new JLabel(labelText);
        textLabel.setForeground(Color.BLACK);

        row.add(iconLabel);
        row.add(textLabel);
        return row;
    }

    private void startAnimation() {
        animation = new Timer(50, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                contentPane.repaint();
            }
        });
        animation.start();
    } // startAnimation

    public void fadeInFinished() {
        glassPane.setVisible(false);
    } // fadeInFinished

    public void fadeOutFinished() {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                contentPane = new CirclesPanel();
                contentPane.setLayout(new BorderLayout());
                WaitAnimation waitAnimation = new WaitAnimation();
                contentPane.add(waitAnimation, BorderLayout.CENTER);
                setContentPane(contentPane);
                validate();
                glassPane.switchDirection();

            }
        });
    } // fadeOutFinished

    public String getTitle() {
        return "About";
    }
}

/* 
 * ======= JSatTrak's main GUI interface================================
 * JSatTrak.java  - Shawn E. Gano,  shawn@gano.name
 * =====================================================================
 *   This file is part of JSatTrak.
 *
 *   Copyright 2007-2018 Shawn E. Gano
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
 * Modifications:
 * - 2026: Modernized Look and Feel with FlatLaf, cleaned up legacy UI dependencies.
 */

package jsattrak.gui;

import bsh.Interpreter;
import bsh.util.JConsole;
import bsh.util.NameCompletionTable;
import com.formdev.flatlaf.FlatLightLaf;
import jsattrak.objects.GroundStation;
import jsattrak.about.AboutDialog;
import com.thoughtworks.xstream.XStream;
import commandclient.CommandClientGUI;
import gov.nasa.worldwind.awt.WorldWindowGLCanvas;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.awt.image.BufferedImage;
import java.beans.PropertyVetoException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.Serializable;
import java.text.SimpleDateFormat;
import java.util.Collection;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JDesktopPane;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JInternalFrame;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JRootPane;
import javax.swing.JSeparator;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.event.InternalFrameEvent;
import javax.swing.event.InternalFrameListener;
import jguiserver.GuiServer;
import jsattrak.awareness.AwarenessStateListener;
import jsattrak.awareness.LaunchRecord;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssSatelliteState;
import jsattrak.awareness.gnss.GnssStateListener;
import jsattrak.awareness.gnss.geometry.GnssDopGrid;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.stations.GnssStationListener;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.analysis.RegionalScanReport;
import jsattrak.awareness.gui.LiveAwarenessInternalFrame;
import jsattrak.awareness.gui.LiveDataSourcesDialog;
import jsattrak.awareness.gui.PayloadTleImportDialog;
import jsattrak.awareness.tle.PayloadTleMatch;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.coverage.CoverageAnalyzer;
import jsattrak.coverage.JSatTrakTimeDependent;
import jsattrak.objects.AbstractSatellite;
import jsattrak.objects.CustomSatellite;
import jsattrak.objects.SatelliteTleSGP4;
import jsattrak.utilities.ConsoleDialog;
import jsattrak.utilities.CustomFileFilter;
import jsattrak.utilities.GroundStationCatalogRepository;
import jsattrak.utilities.J2DEarthPanelSave;
import jsattrak.utilities.J2DPolarEarthPanelSave;
import jsattrak.utilities.J3DEarthComponent;
import jsattrak.utilities.J3DEarthlPanelSave;
import jsattrak.utilities.JstSaveClass;
import jsattrak.utilities.LafChanger;
import jsattrak.utilities.SatPropertyPanelSave;
import jsattrak.utilities.TLE;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;
import jsattrak.utilities.TLEDownloader;
import name.gano.file.FileTypeFilter;
import name.gano.file.SaveImageFile;
import name.gano.swingx.fullscreen.ToggleFullscreen2DWindow;

import org.orekit.data.DataContext;
import org.orekit.data.DataProvidersManager;
import org.orekit.data.DirectoryCrawler;
import org.orekit.data.ZipJarCrawler;

/**
 *
 * @author Shawn E. Gano, shawn@gano.name
 */
public class JSatTrak extends javax.swing.JFrame implements InternalFrameListener, WindowListener, Serializable {
    private String versionStringJOreSatTrak = "Version 0.1 (29 November 2026)";
    private String versionString = "Version 4.2.3  (31 August 2021)";

    // hastable to store all the statelites currently being processed
    private Hashtable<String, AbstractSatellite> satHash = new Hashtable<String, AbstractSatellite>();

    // hastable to store all the Ground Stations
    private Hashtable<String, GroundStation> gsHash = new Hashtable<String, GroundStation>();

    // Vector to store all the 2D windows -- so they can all be updated
    // Vector<J2DEarthPanel> twoDWindowVec = new Vector();
    Vector<J2DEarthPanel> twoDWindowVec = new Vector<J2DEarthPanel>();
    int twoDWindowCount = 0; // running count (for naming)
    Vector<J2DPolarEarthPanel> twoDPolarWindowVec = new Vector<J2DPolarEarthPanel>();
    int twoDPolarWindowCount = 0; // running count (for naming)
    // Satellite property vector to store all the windows (so they can be updated)
    Vector<SatPropertyPanel> satPropWindowVec = new Vector<SatPropertyPanel>();
    // 3D windows
    private Vector<J3DEarthInternalPanel> threeDInternalWindowVec = new Vector<J3DEarthInternalPanel>();
    int threeDInternalWindowCount = 0; // running count (for naming)
    private Vector<J3DEarthPanel> threeDWindowVec = new Vector<J3DEarthPanel>();
    int threeDWindowCount = 0; // running count (for naming)

    // Tracking Tool Dialogs
    private Vector<JTrackingPanel> trackingWindowVec = new Vector<JTrackingPanel>();

    // sat panel - show list of satellites
    JObjectListPanel objListPanel;

    // Live Awareness & Ground Station repository coordinator
    private transient GroundStationCatalogRepository groundStationCatalogRepository;
    private transient LiveAwarenessService liveAwarenessService;
    private transient GnssAwarenessService gnssAwarenessService;
    private transient GnssGeometryService gnssGeometryService;
    private transient GnssStationService gnssStationService;
    private transient GnssIonosphereService gnssIonosphereService;
    private transient GnssSbasService gnssSbasService;
    private transient LiveAwarenessInternalFrame liveAwarenessFrame;
    private transient JGroundStationBrowser openGsBrowser;
    private transient JInternalFrame openGsBrowserFrame;
    private transient List<GroundStationCatalogRepository.CatalogEntry> lastLaunchPadEntries = List.of();
    private final transient AtomicBoolean liveAwarenessShutdown = new AtomicBoolean(false);
    private transient AwarenessStateListener liveAwarenessListener;
    private transient GnssStateListener gnssAwarenessListener;
    private transient GnssGeometryListener gnssGeometryListener;
    private transient GnssStationListener gnssStationListener;
    private transient IonosphereListener gnssIonosphereListener;
    private transient SbasListener gnssSbasListener;
    private transient long lastGnssEpochMillis = Long.MIN_VALUE;
    private transient Thread liveAwarenessShutdownHook;

    // Sun object
    private Sun sun;

    // ----- TIME parameters --------------------
    // UTCG
    // JulianDay currentJulianDate = new JulianDay(); // current sim or real time
    // (Julian Date)
    Time currentJulianDate = new Time(); // current sim or real time (Julian Date)

    // animation parameters
    private Timer playTimer;
    private boolean stopHit = false;
    private int realTimeAnimationRefreshRateMs = 1000; // refresh rate for real time animation
    private int nonRealTimeAnimationRefreshRateMs = 50; // refresh rate for non-real time animation
    private int animationRefreshRateMs = nonRealTimeAnimationRefreshRateMs; // (current)Milliseconds ** this should be
                                                                            // an option somewhere!! - determines CPU
                                                                            // used in animation
    private double animationSimStepSeconds = 1.0; // dt in Days per animation step/time update
    int currentPlayDirection = 0; // 1= forward, -1=backward, =0-no animation step, but can update time
                                  // (esentially a graphic ini or refresh)

    // these are listed in seconds
    double[] timeStepSpeeds = new double[] { 0.0001, 0.001, 0.01, 0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0,
            300.0, 600.0, 1800.0, 3600.0, 43200.0, 86400.0, 604800.0, 2419200.0, 31556926.0 };
    private int currentTimeStepSpeedIndex = 11;

    // date formats for displaying and reading in
    private SimpleDateFormat dateformat = new SimpleDateFormat("dd MMM yyyy HH:mm:ss.SSS z");
    private SimpleDateFormat dateformatShort1 = new SimpleDateFormat("dd MMM y H:m:s.S z");
    private SimpleDateFormat dateformatShort2 = new SimpleDateFormat("dd MMM y H:m:s z"); // no Milliseconds

    // store local time zone for printing
    TimeZone localTZ = TimeZone.getDefault();

    // save file
    private String fileSaveAs = null; // starts out null

    // boolean to see if 3D is working
    boolean threeDWorking = true; // assume it is true?

    // scenario epoch time settings
    private boolean epochTimeEqualsCurrentTime = true; // uses current time for scenario epoch (reset button)
    private Time scenarioEpochDate = new Time(); // scenario epoch if epochTimeisCurrentTime = false

    // icons for animations
    private final Icon idleIcon;
    private final Icon[] busyIcons = new Icon[15];
    private int busyIconIndex = 0;
    Timer messageTimer;
    Timer busyIconTimer;

    // WWJ online/offline mode
    private boolean wwjOfflineMode = false;

    // console for displaying things written to system.out
    ConsoleDialog console;

    // interpreter for bean shell
    JConsole commandConsole = new JConsole();
    public Interpreter beanShellInterp = new Interpreter(commandConsole);

    // time dependent objects that should be update when time is updated -- NEED TO
    // BE SAVED?
    Vector<JSatTrakTimeDependent> timeDependentObjects = new Vector<JSatTrakTimeDependent>();

    // coverage anaylzer tool (default null, until tool opened)
    private CoverageAnalyzer coverageAnalyzer;

    // WorldWindGLCanvas so all 3D windows can share resources like 3D models
    private WorldWindowGLCanvas wwd; // intially null - only created when needed

    // FPS variables
    private long lastFPSms;
    private double fpsAnimation;

    /** Creates new form JSatTrak */
    public JSatTrak() {
        boolean usingNimbus = false; // flag for updating nimbus

        // setup modern FlatLaf look and feel
        try {
            if (!FlatLightLaf.setup()) {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            }
        } catch (Throwable t) {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Throwable fallbackErr) {
                fallbackErr.printStackTrace();
            }
        }

        // set locale for decimal seperator issue?
        // Locale.setDefault(Locale.CANADA_FRENCH); // reproduces TLE parsing error
        // Locale.setDefault(Locale.US); // forces it to work... but maybe not the best
        // way (okay, fixed in SDP4 - set decimal seperator there)

        // setup window position and icon
        // super.setLocation(new java.awt.Point(50,50)); // set inital location
        // setLocationByPlatform(true); // better placement algorithms

        // set icon
        super.setIconImage(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/logo/JOreSatTrak_logo_32.png")));

        // ini GUI
        initComponents();

        // show shadow behind menus
        // Options.setPopupDropShadowEnabled(true);

        // setup look for toolbars:
        // jToolBar.putClientProperty("JToolBar.isRollover", Boolean.TRUE);

        // make it scroll.. need to be smarter about this though!
        // mainDesktopPane.setPreferredSize(new Dimension(600,200));

        // create the console
        try {
            console = new ConsoleDialog(this, false);
        } catch (Exception e) {
            System.out.println("ERROR CREATING CONSOLE:" + e.toString());
        }

        // create Sun object
        sun = new Sun(currentJulianDate.getMJD());

        // create Satelite List Internal Frame (that can never be closed)
        objListPanel = new JObjectListPanel(satHash, gsHash, this);

        // add it to the internal Frame
        satListInternalFrame.setContentPane(objListPanel);

        // Initialize Ground Station repository and Live Awareness coordinators before
        // initial map creation
        this.groundStationCatalogRepository = GroundStationCatalogRepository.createDefault();
        AwarenessSettingsStore awarenessSettingsStore = AwarenessSettingsStore.createDefault();
        this.liveAwarenessService = LiveAwarenessService.createDefault(
                awarenessSettingsStore, this.groundStationCatalogRepository);
        this.gnssAwarenessService = GnssAwarenessService.createDefault(awarenessSettingsStore);
        this.gnssGeometryService = new GnssGeometryService(this.gnssAwarenessService, awarenessSettingsStore);
        this.gnssStationService = new GnssStationService(
                this.gnssAwarenessService, this.gnssGeometryService, awarenessSettingsStore);
        this.gnssIonosphereService = new GnssIonosphereService(
                this.gnssGeometryService, this.gnssStationService, awarenessSettingsStore);
        this.gnssSbasService = new GnssSbasService(
                this.gnssAwarenessService, this.gnssGeometryService, this.gnssIonosphereService,
                awarenessSettingsStore);
        this.lastLaunchPadEntries = loadLaunchApiPadsQuietly();

        // // TEST
        // JObjectListInternalFrame t = new
        // JObjectListInternalFrame(satHash,gsHash,this);
        // this.addInternalFrame(t);

        // by default open a new 2D window to start
        createNew2dWindow();

        // first call to update time to current time:
        currentJulianDate.update2CurrentTime(); // update();// = getCurrentJulianDate(); // ini time

        // just a little touch up -- remove the milliseconds from the time
        int mil = currentJulianDate.get(Time.MILLISECOND);
        currentJulianDate.add(Time.MILLISECOND, 1000 - mil); // remove the milliseconds (so it shows an even second)

        // set time string format
        currentJulianDate.setDateFormat(dateformat);
        scenarioEpochDate.setDateFormat(dateformat);

        updateTime(); // update plots

        // update gui with timestep
        updateTimeStepsDataGUI();

        // auto select local timezon button
        localTimeZoneCheckBox.doClick();

        // this.setVisible(true); // only needed to debug if there is a problem below
        // this point in constructor

        // TEST NOT WORKING!!!!!
        // test if 3d JOGL is working
        // try
        // {
        // GLCanvas canvas = new GLCanvas();
        // }
        // catch(Exception e)
        // {
        // System.out.println("3D ERROR!");
        // JOptionPane.showInternalMessageDialog(mainDesktopPane, "3D Error (Check your
        // JOGL Installation):\n " + e.toString(), "ERROR", JOptionPane.ERROR_MESSAGE);
        //
        // threeDWorking = false;
        // update3Dconfig();
        // }

        // create timers for animations and status messages
        int messageTimeout = 10000; // 10 sec
        messageTimer = new Timer(messageTimeout, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                statusLabel.setText("");
            }
        });
        messageTimer.setRepeats(false);

        // set idle busy icons
        idleIcon = new javax.swing.ImageIcon(getClass().getResource("/icons/busyicons/idle-icon.png"));

        // busy-icon0.png
        for (int i = 0; i < 15; i++) {
            busyIcons[i] = new javax.swing.ImageIcon(getClass().getResource("/icons/busyicons/busy-icon" + i + ".png"));
        }

        // create timer for anumation, animation_rate is the first value
        busyIconTimer = new Timer(30, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                busyIconIndex = (busyIconIndex + 1) % busyIcons.length;
                statusAnimationLabel.setIcon(busyIcons[busyIconIndex]);
            }
        });

        // try it out status messages
        setStatusMessage("Welcome to JSatTrak + Orekit integration: JOreSatTrak  " + versionStringJOreSatTrak
                + ", by Fernando Félix-Redondo");
        setStatusMessage("Heavily based on JSatTrak " + versionString + ", by Shawn E. Gano");
        setStatusMessage("Using Orekit by CS Group");

        // Wire Live Awareness listener, quiet startup, and application shutdown hooks
        registerLiveAwarenessLifecycle();

        // save root app to Bean Shell interperator
        try {

            // name completion
            final NameCompletionTable nct = new NameCompletionTable();
            nct.add(beanShellInterp.getNameSpace());
            commandConsole.setNameCompletion(nct);

            // start the interperator in its own thread
            final Thread thread = new Thread(beanShellInterp, "BeanShell");
            thread.setDaemon(true);
            thread.start();

            // new Thread( beanShellInterp ).start();
            beanShellInterp.set("jsattrak", this);

            // set the scope so it is in this object (no need to use jsattrak. all the time)
            // doesn't work this way?
            // beanShellInterp.eval("setNameSpace(jsattrak.namespace)");

            // set this so closing the bean shell Desktop doesn't close the whole app
            beanShellInterp.eval("bsh.system.shutdownOnExit = false;");

            // so bean shell returns values upon evaluation
            // doesn't seem to work
            // beanShellInterp.eval("show();");

        } catch (Exception e) {
            System.out.println("Error saving main object to bean shell:" + e.toString());
        }

        // Default sats in list: -- load if TLE data is local
        try {
            TLEDownloader tleDownloader = new TLEDownloader();
            if ((new File(tleDownloader.getLocalPath()).exists())
                    && (new File(tleDownloader.getTleFilePath(0)).exists())) {
                // check for a startup script file and run it if it exists
                if ((new File("startup.bsh")).exists()) {
                    // run startup script
                    runScript("startup.bsh");
                } else // default scene - ISS
                {
                    // default startup scene
                    addSat2ListByName("ISS (ZARYA)             ");
                    satHash.get("ISS (ZARYA)             ").setThreeDModelPath("isscomplete/iss_complete.3ds");// set
                                                                                                               // default
                                                                                                               // 3d
                                                                                                               // model
                }
            }
        } catch (Exception e) {
            System.err.println("Error loading Local Default TLE Data");
        }

        // make the GUI large by default -- Nimbus look and feel needs it!
        this.setSize(this.getWidth(), 650);

        // display window in the center of the screen
        Dimension dim = Toolkit.getDefaultToolkit().getScreenSize();
        Point p = this.getLocation();
        int x = (dim.width - this.getWidth()) / 2;
        int y = (dim.height - this.getHeight()) / 2;
        // System.out.println("h" + this.getHeight());
        this.setBounds(x, y, this.getWidth(), this.getHeight() + 1);

        // check for plugin scripts
        checkAndInstallPlugins();

        // Debug for coverage module - for now create it and add it to 2D window
        if (false) {
            coverageAnalyzer = new CoverageAnalyzer(currentJulianDate); // start after first step
            // CoverageAnalyzer coverageAnalyzer = new
            // CoverageAnalyzer(currentJulianDate,timeStepSpeeds[currentTimeStepSpeedIndex]/(24.0*60*60),satHash);
            twoDWindowVec.get(0).addRenderableObject(coverageAnalyzer); // add it to the panel
            coverageAnalyzer.addSatToCoverageAnaylsis("ISS (ZARYA)             ");
            // coverageAnalyzer.addSatToCoverageAnaylsis("test");
            timeDependentObjects.add(coverageAnalyzer); // add object to time updates
            twoDWindowVec.get(0).setShowLatLonLines(false);
            twoDWindowVec.get(0).setDrawSun(false);
            twoDWindowVec.get(0).setShowDateTime(false);
        }

        // fire resize function - to correct "dissapearing or transparent windows"
        // issues
        int sizeJump = 1;
        this.setSize(this.getSize().width + sizeJump, this.getSize().height + sizeJump);
        this.setSize(this.getSize().width - sizeJump, this.getSize().height - sizeJump);

        // DEBUG - testing earht lights
        // this.twoDWindowVec.get(0).setShowEarthLightsMask(true);

        // for some reason nimbus has to be reapplied to work correctly
        if (usingNimbus) {
            try {
                UIManager.setLookAndFeel("com.sun.java.swing.plaf.nimbus.NimbusLookAndFeel");
                SwingUtilities.updateComponentTreeUI(this); // apply look and feel over current L&F (otherwise nimbus
                                                            // shows up in correctly)
            } catch (Exception ex) {
                System.out.println("Sorry no Nimbus LookAndFeel needs java 6u10 or higher!");
                // ex.printStackTrace();
            }
        } // if using nimbus

    } // constructor

    public void checkAndInstallPlugins() {
        // first clean out all current plugins displayed (in case it is refreshed)
        pluginMenu.removeAll();

        // see if plugin directory exisits
        File rootFile = new File("plugins");

        // make sure plugins exist and is a dirctory
        if (rootFile.exists() && rootFile.isDirectory()) {
            System.out.println("Plugin Directory Exists:");

            // create action for plugin menu items
            AbstractAction pluginAction = new AbstractAction() {
                public void actionPerformed(ActionEvent e) {
                    runPluginAction(e);
                }
            };

            // for each file in plugin dir with extension .bsh
            for (String fileName : rootFile.list(new FileTypeFilter("bsh"))) {
                String menuName = fileName.substring(0, fileName.length() - 4);

                JMenuItem newPluginMenuItem = new JMenuItem(menuName);
                pluginMenu.add(newPluginMenuItem);
                System.out.println("Loading plugin: " + fileName);

                newPluginMenuItem.setAction(pluginAction); // add action
                newPluginMenuItem.setText(menuName); // reset name on menu item (since action over writes it)
            }

        } // plugin loading

        // add seperator
        pluginMenu.add(new JSeparator());

        AbstractAction refreshPluginAction = new AbstractAction("Refresh Plugins List") {
            public void actionPerformed(ActionEvent e) {
                checkAndInstallPlugins();
            }
        };
        pluginMenu.add(new JMenuItem(refreshPluginAction));

        // load in all plugins with right file extension

    } // checkAndInstallPlugins

    /**
     * This method is called from within the constructor to
     * initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is
     * always regenerated by the Form Editor.
     */
    // <editor-fold defaultstate="collapsed" desc="Generated
    // Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        jMenuItem1 = new javax.swing.JMenuItem();
        jMenuItem2 = new javax.swing.JMenuItem();
        jPanel3 = new javax.swing.JPanel();
        jToolBar = new javax.swing.JToolBar();
        saveButton = new javax.swing.JButton();
        openSatBrowserButton = new javax.swing.JButton();
        openGSbrowser = new javax.swing.JButton();
        openLiveAwarenessButton = new javax.swing.JButton();
        resetTimeButton = new javax.swing.JButton();
        playBackButton = new javax.swing.JButton();
        stepBackButton = new javax.swing.JButton();
        stopButton = new javax.swing.JButton();
        stepForwardTimeButton = new javax.swing.JButton();
        playButton = new javax.swing.JButton();
        incrementTimeStepButton = new javax.swing.JButton();
        timeStepLabel = new javax.swing.JLabel();
        decementTimeStepButton = new javax.swing.JButton();
        dateTextField = new javax.swing.JTextField();
        realTimeModeCheckBox = new javax.swing.JCheckBox();
        jLabel2 = new javax.swing.JLabel();
        localTimeZoneCheckBox = new javax.swing.JCheckBox();
        zoomIntoggleButton = new javax.swing.JToggleButton();
        zoomOuttoggleButton = new javax.swing.JToggleButton();
        recenterToggleButton = new javax.swing.JToggleButton();
        screenShotButton = new javax.swing.JButton();
        createMovieButton = new javax.swing.JButton();
        toolbar3DWindowButton = new javax.swing.JButton();
        desktopPanel = new javax.swing.JPanel();
        desktopScrollPane = new javax.swing.JScrollPane();
        mainDesktopPane = new javax.swing.JDesktopPane();
        satListInternalFrame = new javax.swing.JInternalFrame();
        statusPanel = new javax.swing.JPanel();
        jSeparator7 = new javax.swing.JSeparator();
        statusLabel = new javax.swing.JLabel();
        statusProgressBar = new javax.swing.JProgressBar();
        statusAnimationLabel = new javax.swing.JLabel();
        jMenuBar1 = new javax.swing.JMenuBar();
        fileMenu = new javax.swing.JMenu();
        newMenuItem = new javax.swing.JMenuItem();
        openMenuItem = new javax.swing.JMenuItem();
        closeMenuItem = new javax.swing.JMenuItem();
        saveMenuItem = new javax.swing.JMenuItem();
        saveAsMenuItem = new javax.swing.JMenuItem();
        jSeparator2 = new javax.swing.JSeparator();
        exitMenuItem = new javax.swing.JMenuItem();
        simMenu = new javax.swing.JMenu();
        simPropMenuItem = new javax.swing.JMenuItem();
        jSeparator3 = new javax.swing.JSeparator();
        realTimeMenuItem = new javax.swing.JMenuItem();
        nonRealTimeMenuItem = new javax.swing.JMenuItem();
        jSeparator4 = new javax.swing.JSeparator();
        utcTimeMenuItem = new javax.swing.JMenuItem();
        localTimeMenuItem = new javax.swing.JMenuItem();
        utilitiesMenu = new javax.swing.JMenu();
        tleLoaderMenuItem = new javax.swing.JMenuItem();
        liveDataSourcesMenuItem = new javax.swing.JMenuItem();
        jSeparator6 = new javax.swing.JSeparator();
        trackToolMenuItem = new javax.swing.JMenuItem();
        coverageMenuItem = new javax.swing.JMenuItem();
        jSeparator10 = new javax.swing.JSeparator();
        movieWholeAppMenuItem = new javax.swing.JMenuItem();
        jSeparator11 = new javax.swing.JSeparator();
        commandServerMenuItem = new javax.swing.JMenuItem();
        commandClientMenuItem = new javax.swing.JMenuItem();
        new3DwindowMenu = new javax.swing.JMenu();
        showSatBrowser = new javax.swing.JMenuItem();
        showGSBrowserMenuItem = new javax.swing.JMenuItem();
        liveAwarenessMenuItem = new javax.swing.JMenuItem();
        jSeparator5 = new javax.swing.JSeparator();
        new2DWindowMenuItem = new javax.swing.JMenuItem();
        new2DPolarWindowMenuItem = new javax.swing.JMenuItem();
        newInternal3DWindowMenuItem = new javax.swing.JMenuItem();
        newExternal3DWindowMenuItem = new javax.swing.JMenuItem();
        jSeparator1 = new javax.swing.JSeparator();
        twoDwindowPropMenuItem = new javax.swing.JMenuItem();
        jMenuItem3 = new javax.swing.JMenuItem();
        jSeparator8 = new javax.swing.JSeparator();
        consoleMenuItem = new javax.swing.JMenuItem();
        jSeparator9 = new javax.swing.JSeparator();
        commandShellMenuItem = new javax.swing.JMenuItem();
        commandShellDesktopMenuItem = new javax.swing.JMenuItem();
        pluginMenu = new javax.swing.JMenu();
        helpMenu = new javax.swing.JMenu();
        sysPropsMenuItem = new javax.swing.JMenuItem();
        lookFeelMenuItem = new javax.swing.JMenuItem();
        aboutMenuItem = new javax.swing.JMenuItem();

        jMenuItem1.setText("jMenuItem1");

        jMenuItem2.setText("jMenuItem2");

        setDefaultCloseOperation(javax.swing.WindowConstants.EXIT_ON_CLOSE);
        setTitle("JOreSatTrak"); // NOI18N

        jPanel3.setLayout(new java.awt.BorderLayout());

        jToolBar.setRollover(true);

        saveButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/document-save.png"))); // NOI18N
        saveButton.setToolTipText("Save"); // NOI18N
        saveButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                saveButtonActionPerformed(evt);
            }
        });
        jToolBar.add(saveButton);

        openSatBrowserButton
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/custom/sat_icon_tle.png"))); // NOI18N
        openSatBrowserButton.setToolTipText("Open Satellite Browser"); // NOI18N
        openSatBrowserButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openSatBrowserButtonActionPerformed(evt);
            }
        });
        jToolBar.add(openSatBrowserButton);

        openGSbrowser.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/custom/groundStation_obj.png"))); // NOI18N
        openGSbrowser.setToolTipText("Open Ground Station Browser");
        openGSbrowser.setFocusable(false);
        openGSbrowser.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        openGSbrowser.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        openGSbrowser.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openGSbrowserActionPerformed(evt);
            }
        });
        jToolBar.add(openGSbrowser);

        openLiveAwarenessButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/Orbit.png"))); // NOI18N
        openLiveAwarenessButton.setToolTipText("Open Live Awareness Hub");
        openLiveAwarenessButton.setFocusable(false);
        openLiveAwarenessButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        openLiveAwarenessButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        openLiveAwarenessButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openOrFocusLiveAwareness();
            }
        });
        jToolBar.add(openLiveAwarenessButton);

        resetTimeButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/media-seek-backward.png"))); // NOI18N
        resetTimeButton.setToolTipText("Reset To Current Time or Epoch"); // NOI18N
        resetTimeButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                resetTimeButtonActionPerformed(evt);
            }
        });
        jToolBar.add(resetTimeButton);

        playBackButton.setIcon(new javax.swing.ImageIcon(
                getClass().getResource("/icons/gnome_2_18/media-playback-playbackwards.png"))); // NOI18N
        playBackButton.setToolTipText("Play Backwards"); // NOI18N
        playBackButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                playBackButtonActionPerformed(evt);
            }
        });
        jToolBar.add(playBackButton);

        stepBackButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/media-skip-backward.png"))); // NOI18N
        stepBackButton.setToolTipText("Step Backwards"); // NOI18N
        stepBackButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                stepBackButtonActionPerformed(evt);
            }
        });
        jToolBar.add(stepBackButton);

        stopButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/media-playback-stop.png"))); // NOI18N
        stopButton.setToolTipText("Stop Animation"); // NOI18N
        stopButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                stopButtonActionPerformed(evt);
            }
        });
        jToolBar.add(stopButton);

        stepForwardTimeButton
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/media-skip-forward.png"))); // NOI18N
        stepForwardTimeButton.setToolTipText("Step Forwards"); // NOI18N
        stepForwardTimeButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                stepForwardTimeButtonActionPerformed(evt);
            }
        });
        jToolBar.add(stepForwardTimeButton);

        playButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/media-playback-start.png"))); // NOI18N
        playButton.setToolTipText("Play Forwards"); // NOI18N
        playButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                playButtonActionPerformed(evt);
            }
        });
        jToolBar.add(playButton);

        incrementTimeStepButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/view-sort-ascending.png"))); // NOI18N
        incrementTimeStepButton.setToolTipText("Faster"); // NOI18N
        incrementTimeStepButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                incrementTimeStepButtonActionPerformed(evt);
            }
        });
        jToolBar.add(incrementTimeStepButton);

        timeStepLabel.setForeground(new java.awt.Color(102, 102, 102));
        timeStepLabel.setHorizontalAlignment(javax.swing.SwingConstants.CENTER);
        timeStepLabel.setText("10s"); // NOI18N
        timeStepLabel.setToolTipText("Time Step [sec]"); // NOI18N
        timeStepLabel.setMaximumSize(new java.awt.Dimension(40, 14));
        timeStepLabel.setMinimumSize(new java.awt.Dimension(40, 14));
        jToolBar.add(timeStepLabel);

        decementTimeStepButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/view-sort-descending.png"))); // NOI18N
        decementTimeStepButton.setToolTipText("Slower"); // NOI18N
        decementTimeStepButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                decementTimeStepButtonActionPerformed(evt);
            }
        });
        jToolBar.add(decementTimeStepButton);

        dateTextField.setText("Date/Time"); // NOI18N
        dateTextField.setToolTipText("UTC Date/Time"); // NOI18N
        dateTextField.setPreferredSize(new java.awt.Dimension(200, 27));
        dateTextField.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                dateTextFieldActionPerformed(evt);
            }
        });
        jToolBar.add(dateTextField);

        realTimeModeCheckBox.setToolTipText("Real Time Mode"); // NOI18N
        realTimeModeCheckBox.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 0, 0, 0));
        realTimeModeCheckBox.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                realTimeModeCheckBoxActionPerformed(evt);
            }
        });
        jToolBar.add(realTimeModeCheckBox);

        jLabel2.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/xclock.png"))); // NOI18N
        jLabel2.setToolTipText("Real Time Mode"); // NOI18N
        jToolBar.add(jLabel2);

        localTimeZoneCheckBox.setText("Local TZ"); // NOI18N
        localTimeZoneCheckBox.setToolTipText("Display Local Time Zone? (Otherwise UTC)"); // NOI18N
        localTimeZoneCheckBox.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 0, 0, 0));
        localTimeZoneCheckBox.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                localTimeZoneCheckBoxActionPerformed(evt);
            }
        });
        jToolBar.add(localTimeZoneCheckBox);

        zoomIntoggleButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/zoom-in.png"))); // NOI18N
        zoomIntoggleButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                zoomIntoggleButtonActionPerformed(evt);
            }
        });
        jToolBar.add(zoomIntoggleButton);

        zoomOuttoggleButton
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/zoom-out.png"))); // NOI18N
        zoomOuttoggleButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                zoomOuttoggleButtonActionPerformed(evt);
            }
        });
        jToolBar.add(zoomOuttoggleButton);

        recenterToggleButton
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/zoom-best-fit.png"))); // NOI18N
        recenterToggleButton.setToolTipText("2D Recenter"); // NOI18N
        recenterToggleButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                recenterToggleButtonActionPerformed(evt);
            }
        });
        jToolBar.add(recenterToggleButton);

        screenShotButton.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/applets-screenshooter.png"))); // NOI18N
        screenShotButton.setToolTipText("Take Screen Shot of Current Window"); // NOI18N
        screenShotButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                screenShotButtonActionPerformed(evt);
            }
        });
        jToolBar.add(screenShotButton);

        createMovieButton
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/applications-multimedia.png"))); // NOI18N
        createMovieButton.setToolTipText("Create Movie of Selected Window");
        createMovieButton.setFocusable(false);
        createMovieButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        createMovieButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        createMovieButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                createMovieButtonActionPerformed(evt);
            }
        });
        jToolBar.add(createMovieButton);

        toolbar3DWindowButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/emblem-web.png"))); // NOI18N
        toolbar3DWindowButton.setToolTipText("New 3D Window (External)");
        toolbar3DWindowButton.setFocusable(false);
        toolbar3DWindowButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        toolbar3DWindowButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        toolbar3DWindowButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                toolbar3DWindowButtonActionPerformed(evt);
            }
        });
        jToolBar.add(toolbar3DWindowButton);

        jPanel3.add(jToolBar, java.awt.BorderLayout.NORTH);

        desktopPanel.setAutoscrolls(true);

        desktopScrollPane.setAutoscrolls(true);

        mainDesktopPane.setDoubleBuffered(true);
        mainDesktopPane.setLayout(null);

        satListInternalFrame.setIconifiable(true);
        satListInternalFrame.setMaximizable(true);
        satListInternalFrame.setResizable(true);
        satListInternalFrame.setTitle("Object List"); // NOI18N
        satListInternalFrame
                .setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png"))); // NOI18N
        satListInternalFrame.setVisible(true);

        javax.swing.GroupLayout satListInternalFrameLayout = new javax.swing.GroupLayout(
                satListInternalFrame.getContentPane());
        satListInternalFrame.getContentPane().setLayout(satListInternalFrameLayout);
        satListInternalFrameLayout.setHorizontalGroup(
                satListInternalFrameLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addGap(0, 166, Short.MAX_VALUE));
        satListInternalFrameLayout.setVerticalGroup(
                satListInternalFrameLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addGap(0, 304, Short.MAX_VALUE));

        mainDesktopPane.add(satListInternalFrame);
        satListInternalFrame.setBounds(610, 5, 190, 350);

        desktopScrollPane.setViewportView(mainDesktopPane);

        javax.swing.GroupLayout desktopPanelLayout = new javax.swing.GroupLayout(desktopPanel);
        desktopPanel.setLayout(desktopPanelLayout);
        desktopPanelLayout.setHorizontalGroup(
                desktopPanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addComponent(desktopScrollPane));
        desktopPanelLayout.setVerticalGroup(
                desktopPanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addComponent(desktopScrollPane));

        jPanel3.add(desktopPanel, java.awt.BorderLayout.CENTER);

        getContentPane().add(jPanel3, java.awt.BorderLayout.CENTER);

        statusPanel.setPreferredSize(new java.awt.Dimension(0, 26));

        statusLabel.setForeground(new java.awt.Color(102, 102, 102));

        statusProgressBar.setVisible(false); // start out invisible
        statusProgressBar.setStringPainted(true);

        statusAnimationLabel
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/busyicons/idle-icon.png"))); // NOI18N

        javax.swing.GroupLayout statusPanelLayout = new javax.swing.GroupLayout(statusPanel);
        statusPanel.setLayout(statusPanelLayout);
        statusPanelLayout.setHorizontalGroup(
                statusPanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addComponent(jSeparator7, javax.swing.GroupLayout.Alignment.TRAILING,
                                javax.swing.GroupLayout.DEFAULT_SIZE, 977, Short.MAX_VALUE)
                        .addGroup(javax.swing.GroupLayout.Alignment.TRAILING, statusPanelLayout.createSequentialGroup()
                                .addContainerGap()
                                .addComponent(statusLabel, javax.swing.GroupLayout.DEFAULT_SIZE, 785, Short.MAX_VALUE)
                                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                                .addComponent(statusProgressBar, javax.swing.GroupLayout.PREFERRED_SIZE,
                                        javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.UNRELATED)
                                .addComponent(statusAnimationLabel)
                                .addContainerGap()));
        statusPanelLayout.setVerticalGroup(
                statusPanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                        .addGroup(statusPanelLayout.createSequentialGroup()
                                .addComponent(jSeparator7, javax.swing.GroupLayout.PREFERRED_SIZE, 5,
                                        javax.swing.GroupLayout.PREFERRED_SIZE)
                                .addGap(1, 1, 1)
                                .addGroup(
                                        statusPanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                                                .addComponent(statusLabel, javax.swing.GroupLayout.DEFAULT_SIZE,
                                                        javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                                                .addComponent(statusAnimationLabel)
                                                .addComponent(statusProgressBar, javax.swing.GroupLayout.DEFAULT_SIZE,
                                                        javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE))
                                .addContainerGap()));

        getContentPane().add(statusPanel, java.awt.BorderLayout.SOUTH);

        fileMenu.setText("File"); // NOI18N

        newMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/window-new.png"))); // NOI18N
        newMenuItem.setText("New Scenario"); // NOI18N
        newMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                newMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(newMenuItem);

        openMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/folder-open.png"))); // NOI18N
        openMenuItem.setText("Open..."); // NOI18N
        openMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(openMenuItem);

        closeMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/window-close.png"))); // NOI18N
        closeMenuItem.setText("Close"); // NOI18N
        closeMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                closeMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(closeMenuItem);

        saveMenuItem.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_S, java.awt.event.InputEvent.CTRL_MASK));
        saveMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/document-save.png"))); // NOI18N
        saveMenuItem.setText("Save"); // NOI18N
        saveMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                saveMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(saveMenuItem);

        saveAsMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/document-save-as.png"))); // NOI18N
        saveAsMenuItem.setText("Save As..."); // NOI18N
        saveAsMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                saveAsMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(saveAsMenuItem);
        fileMenu.add(jSeparator2);

        exitMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/process-stop.png"))); // NOI18N
        exitMenuItem.setText("Exit"); // NOI18N
        exitMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                exitMenuItemActionPerformed(evt);
            }
        });
        fileMenu.add(exitMenuItem);

        jMenuBar1.add(fileMenu);

        simMenu.setText("Simulation"); // NOI18N

        simPropMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/control-center2.png"))); // NOI18N
        simPropMenuItem.setText("Properties"); // NOI18N
        simPropMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                simPropMenuItemActionPerformed(evt);
            }
        });
        simMenu.add(simPropMenuItem);
        simMenu.add(jSeparator3);

        realTimeMenuItem.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_R, java.awt.event.InputEvent.CTRL_MASK));
        realTimeMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/xclock.png"))); // NOI18N
        realTimeMenuItem.setText("Real Time Mode"); // NOI18N
        realTimeMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                realTimeMenuItemActionPerformed(evt);
            }
        });
        simMenu.add(realTimeMenuItem);

        nonRealTimeMenuItem.setAccelerator(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_R,
                java.awt.event.InputEvent.SHIFT_MASK | java.awt.event.InputEvent.CTRL_MASK));
        nonRealTimeMenuItem.setText("Non-Real Time Mode"); // NOI18N
        nonRealTimeMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                nonRealTimeMenuItemActionPerformed(evt);
            }
        });
        simMenu.add(nonRealTimeMenuItem);
        simMenu.add(jSeparator4);

        utcTimeMenuItem.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_U, java.awt.event.InputEvent.CTRL_MASK));
        utcTimeMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/appointment-soon.png"))); // NOI18N
        utcTimeMenuItem.setText("UTC Time Zone"); // NOI18N
        utcTimeMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                utcTimeMenuItemActionPerformed(evt);
            }
        });
        simMenu.add(utcTimeMenuItem);

        localTimeMenuItem.setAccelerator(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_U,
                java.awt.event.InputEvent.SHIFT_MASK | java.awt.event.InputEvent.CTRL_MASK));
        localTimeMenuItem.setText("Local Time Zone"); // NOI18N
        localTimeMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                localTimeMenuItemActionPerformed(evt);
            }
        });
        simMenu.add(localTimeMenuItem);

        jMenuBar1.add(simMenu);

        utilitiesMenu.setText("Utilities"); // NOI18N
        utilitiesMenu.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                utilitiesMenuActionPerformed(evt);
            }
        });

        tleLoaderMenuItem.setIcon(new javax.swing.ImageIcon(
                getClass().getResource("/icons/tango_blue_materia/network-transmit-receive.png"))); // NOI18N
        tleLoaderMenuItem.setText("Update Satellite TLE Data"); // NOI18N
        tleLoaderMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                tleLoaderMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(tleLoaderMenuItem);

        liveDataSourcesMenuItem.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/other/applications-internet.png"))); // NOI18N
        liveDataSourcesMenuItem.setText("Live Data Sources..."); // NOI18N
        liveDataSourcesMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openLiveDataSourcesDialog();
            }
        });
        utilitiesMenu.add(liveDataSourcesMenuItem);
        utilitiesMenu.add(jSeparator6);

        trackToolMenuItem.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_T, java.awt.event.InputEvent.CTRL_MASK));
        trackToolMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/network-wireless.png"))); // NOI18N
        trackToolMenuItem.setText("Tracking Tool"); // NOI18N
        trackToolMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                trackToolMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(trackToolMenuItem);

        coverageMenuItem.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/other/preferences-system-network-proxy.png"))); // NOI18N
        coverageMenuItem.setText("Coverage Analysis");
        coverageMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                coverageMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(coverageMenuItem);
        utilitiesMenu.add(jSeparator10);

        movieWholeAppMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/applications-multimedia.png"))); // NOI18N
        movieWholeAppMenuItem.setText("Create Movie of Application");
        movieWholeAppMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                movieWholeAppMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(movieWholeAppMenuItem);
        utilitiesMenu.add(jSeparator11);

        commandServerMenuItem.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/tango_blue_materia/network-receive.png"))); // NOI18N
        commandServerMenuItem.setText("Command Server");
        commandServerMenuItem.setToolTipText("TCP/IP command server");
        commandServerMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commandServerMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(commandServerMenuItem);

        commandClientMenuItem.setText("Command Client");
        commandClientMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commandClientMenuItemActionPerformed(evt);
            }
        });
        utilitiesMenu.add(commandClientMenuItem);

        jMenuBar1.add(utilitiesMenu);

        new3DwindowMenu.setText("Windows"); // NOI18N
        new3DwindowMenu.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                new3DwindowMenuActionPerformed(evt);
            }
        });

        showSatBrowser.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_B, java.awt.event.InputEvent.CTRL_MASK));
        showSatBrowser.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/custom/folder-open_sat.png"))); // NOI18N
        showSatBrowser.setText("Satellite Browser"); // NOI18N
        showSatBrowser.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                showSatBrowserActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(showSatBrowser);

        showGSBrowserMenuItem.setAccelerator(
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_G, java.awt.event.InputEvent.CTRL_MASK));
        showGSBrowserMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/custom/folder-open_gs.png"))); // NOI18N
        showGSBrowserMenuItem.setText("Ground Station Browser"); // NOI18N
        showGSBrowserMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                showGSBrowserMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(showGSBrowserMenuItem);

        liveAwarenessMenuItem.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/other/Orbit.png"))); // NOI18N
        liveAwarenessMenuItem.setText("Live Awareness"); // NOI18N
        liveAwarenessMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                openOrFocusLiveAwareness();
            }
        });
        new3DwindowMenu.add(liveAwarenessMenuItem);
        new3DwindowMenu.add(jSeparator5);

        new2DWindowMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/gnome-mime-image.png"))); // NOI18N
        new2DWindowMenuItem.setText("New 2D Window"); // NOI18N
        new2DWindowMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                new2DWindowMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(new2DWindowMenuItem);

        new2DPolarWindowMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/gnome-mime-image.png"))); // NOI18N
        new2DPolarWindowMenuItem.setText("New 2D Polar Window"); // NOI18N
        new2DPolarWindowMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                createNew2dPolarWindow();
            }
        });
        new3DwindowMenu.add(new2DPolarWindowMenuItem);

        newInternal3DWindowMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/emblem-web.png"))); // NOI18N
        newInternal3DWindowMenuItem.setText("New 3D Window (Internal)"); // NOI18N
        newInternal3DWindowMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                newInternal3DWindowMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(newInternal3DWindowMenuItem);

        newExternal3DWindowMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/emblem-web.png"))); // NOI18N
        newExternal3DWindowMenuItem.setText("New 3D Window (External)"); // NOI18N
        newExternal3DWindowMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                newExternal3DWindowMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(newExternal3DWindowMenuItem);
        new3DwindowMenu.add(jSeparator1);

        twoDwindowPropMenuItem
                .setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/preferences-system.png"))); // NOI18N
        twoDwindowPropMenuItem.setText("2D Window Properties"); // NOI18N
        twoDwindowPropMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                twoDwindowPropMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(twoDwindowPropMenuItem);

        jMenuItem3.setText("2D Window Full Screen [beta]");
        jMenuItem3.setToolTipText("Experimental: may not exit correctly (using the esc key)");
        jMenuItem3.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                jMenuItem3ActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(jMenuItem3);
        new3DwindowMenu.add(jSeparator8);

        consoleMenuItem.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/logviewer.png"))); // NOI18N
        consoleMenuItem.setText("Log Console");
        consoleMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                consoleMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(consoleMenuItem);
        new3DwindowMenu.add(jSeparator9);

        commandShellMenuItem.setIcon(
                new javax.swing.ImageIcon(getClass().getResource("/icons/tango_blue_materia/utilities-terminal.png"))); // NOI18N
        commandShellMenuItem.setText("Command Shell");
        commandShellMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commandShellMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(commandShellMenuItem);

        commandShellDesktopMenuItem.setText("Command Shell Desktop");
        commandShellDesktopMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commandShellDesktopMenuItemActionPerformed(evt);
            }
        });
        new3DwindowMenu.add(commandShellDesktopMenuItem);

        jMenuBar1.add(new3DwindowMenu);

        pluginMenu.setText("Plugins");
        jMenuBar1.add(pluginMenu);

        helpMenu.setText("Help"); // NOI18N

        helpMenu.add(jsattrak.help.AcademyTutorialsMenuBuilder.buildDefaultTutorialsMenu(this));
        helpMenu.addSeparator();

        sysPropsMenuItem.setText("System Properties..."); // NOI18N
        sysPropsMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                sysPropsMenuItemActionPerformed(evt);
            }
        });
        helpMenu.add(sysPropsMenuItem);

        lookFeelMenuItem.setText("App Look and Feel...");
        lookFeelMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                lookFeelMenuItemActionPerformed(evt);
            }
        });
        helpMenu.add(lookFeelMenuItem);

        JMenuItem gnssHelpMenuItem = new JMenuItem("GNSS Constellation Status Help...");
        gnssHelpMenuItem.addActionListener(evt -> showGnssHelpDialog());
        helpMenu.add(gnssHelpMenuItem);

        aboutMenuItem.setText("About..."); // NOI18N
        aboutMenuItem.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                aboutMenuItemActionPerformed(evt);
            }
        });
        helpMenu.add(aboutMenuItem);

        jMenuBar1.add(helpMenu);

        setJMenuBar(jMenuBar1);

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void sysPropsMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_sysPropsMenuItemActionPerformed
    {// GEN-HEADEREND:event_sysPropsMenuItemActionPerformed
        SystemPropertiesDialog spd = new SystemPropertiesDialog(this, false);
        setLookandFeel(spd);
        spd.setVisible(true);
    }// GEN-LAST:event_sysPropsMenuItemActionPerformed

    private void localTimeMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_localTimeMenuItemActionPerformed
    {// GEN-HEADEREND:event_localTimeMenuItemActionPerformed
        if (!localTimeZoneCheckBox.isSelected()) {
            localTimeZoneCheckBox.doClick();
        }
    }// GEN-LAST:event_localTimeMenuItemActionPerformed

    private void utcTimeMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_utcTimeMenuItemActionPerformed
    {// GEN-HEADEREND:event_utcTimeMenuItemActionPerformed

        if (localTimeZoneCheckBox.isSelected()) {
            localTimeZoneCheckBox.doClick();
        }
    }// GEN-LAST:event_utcTimeMenuItemActionPerformed

    private void nonRealTimeMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_nonRealTimeMenuItemActionPerformed
    {// GEN-HEADEREND:event_nonRealTimeMenuItemActionPerformed
        if (realTimeModeCheckBox.isSelected()) {
            realTimeModeCheckBox.doClick();
        }
    }// GEN-LAST:event_nonRealTimeMenuItemActionPerformed

    private void realTimeMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_realTimeMenuItemActionPerformed
    {// GEN-HEADEREND:event_realTimeMenuItemActionPerformed
        if (!realTimeModeCheckBox.isSelected()) {
            realTimeModeCheckBox.doClick();
        }
    }// GEN-LAST:event_realTimeMenuItemActionPerformed

    private void newMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_newMenuItemActionPerformed
    {// GEN-HEADEREND:event_newMenuItemActionPerformed

        // make sure you can close the current senario
        boolean closed = closeScenario(true); // make sure it is okay to close current scenario?

        if (!closed) {
            return;
        }

        // okay now create default layout:
        // by default open a new 2D window to start
        createNew2dWindow();

        // first call to update time to current time:
        currentJulianDate.update2CurrentTime();// .update();// = getCurrentJulianDate(); // ini time
        // set time string format
        currentJulianDate.setDateFormat(dateformat);

        updateTime(); // update plots

        // update gui with timestep
        updateTimeStepsDataGUI();

        // Default sats in list: -- load if TLE data is local
        TLEDownloader tleDownloader = new TLEDownloader();
        if ((new File(tleDownloader.getLocalPath()).exists()) && (new File(tleDownloader.getTleFilePath(0)).exists())) {
            addSat2ListByName("ISS (ZARYA)             ");
        }

        // set default epoch time to be current time
        epochTimeEqualsCurrentTime = true;
        // other default settings
        realTimeAnimationRefreshRateMs = 1000; // refresh rate for real time animation
        nonRealTimeAnimationRefreshRateMs = 50;

    }// GEN-LAST:event_newMenuItemActionPerformed

    private void exitMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_exitMenuItemActionPerformed
    {// GEN-HEADEREND:event_exitMenuItemActionPerformed
     // how to exit:
        shutdownLiveAwareness();
        this.dispose(); // close app
        System.exit(0); // SEG added 26 May 2009 bug fix
    }// GEN-LAST:event_exitMenuItemActionPerformed

    private void saveAsMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_saveAsMenuItemActionPerformed
    {// GEN-HEADEREND:event_saveAsMenuItemActionPerformed
        saveAppAs();
    }// GEN-LAST:event_saveAsMenuItemActionPerformed

    private void saveMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_saveMenuItemActionPerformed
    {// GEN-HEADEREND:event_saveMenuItemActionPerformed
        if (getFileSaveAs() == null || getFileSaveAs().length() == 0) {
            // then we need to save as
            saveAppAs();
        } else {
            saveApp(getFileSaveAs());
        }
    }// GEN-LAST:event_saveMenuItemActionPerformed

    private void openMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_openMenuItemActionPerformed
    {// GEN-HEADEREND:event_openMenuItemActionPerformed
        openFile();
    }// GEN-LAST:event_openMenuItemActionPerformed

    private void closeMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_closeMenuItemActionPerformed
    {// GEN-HEADEREND:event_closeMenuItemActionPerformed
        closeScenario(true);
    }// GEN-LAST:event_closeMenuItemActionPerformed

    private void saveButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_saveButtonActionPerformed
    {// GEN-HEADEREND:event_saveButtonActionPerformed

        if (getFileSaveAs() == null || getFileSaveAs().length() == 0) {
            // then we need to save as
            saveAppAs();
        } else {
            saveApp(getFileSaveAs());
        }

    }// GEN-LAST:event_saveButtonActionPerformed

    private void new3DwindowMenuActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_new3DwindowMenuActionPerformed
    {// GEN-HEADEREND:event_new3DwindowMenuActionPerformed
     // TODO add your handling code here:
    }// GEN-LAST:event_new3DwindowMenuActionPerformed

    private void simPropMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_simPropMenuItemActionPerformed
    {// GEN-HEADEREND:event_simPropMenuItemActionPerformed
        SimulationPropPanel propPanel = new SimulationPropPanel(this);

        // create new internal frame window
        JInternalFrame iframe = new JInternalFrame("Simulation Properties", true, true, true, true);

        iframe.setContentPane(propPanel);
        iframe.setSize(305 + 35, 335 + 115); // w, h
        iframe.setLocation(15, 20);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // save frame
        propPanel.setInternalFrame(iframe);

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }
    }// GEN-LAST:event_simPropMenuItemActionPerformed

    private void twoDwindowPropMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_twoDwindowPropMenuItemActionPerformed
    {// GEN-HEADEREND:event_twoDwindowPropMenuItemActionPerformed

        // create a new internal window by passing in infor of current panel
        open2dWindowOptions();

    }// GEN-LAST:event_twoDwindowPropMenuItemActionPerformed

    private void screenShotButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_screenShotButtonActionPerformed
    {// GEN-HEADEREND:event_screenShotButtonActionPerformed
        createScreenCapture();
    }// GEN-LAST:event_screenShotButtonActionPerformed

    private void openSatBrowserButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_openSatBrowserButtonActionPerformed
    {// GEN-HEADEREND:event_openSatBrowserButtonActionPerformed
        showSatBrowserInternalFrame();
    }// GEN-LAST:event_openSatBrowserButtonActionPerformed

    private void recenterToggleButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_recenterToggleButtonActionPerformed
    {// GEN-HEADEREND:event_recenterToggleButtonActionPerformed
        zoomIntoggleButton.setSelected(false);
        zoomOuttoggleButton.setSelected(false);
    }// GEN-LAST:event_recenterToggleButtonActionPerformed

    private void zoomOuttoggleButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_zoomOuttoggleButtonActionPerformed
    {// GEN-HEADEREND:event_zoomOuttoggleButtonActionPerformed
     // make other zoom button unselected
        zoomIntoggleButton.setSelected(false);
        recenterToggleButton.setSelected(false);
    }// GEN-LAST:event_zoomOuttoggleButtonActionPerformed

    private void zoomIntoggleButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_zoomIntoggleButtonActionPerformed
    {// GEN-HEADEREND:event_zoomIntoggleButtonActionPerformed
     // make other zoom button unselected
        zoomOuttoggleButton.setSelected(false); // does this trigger an event on other?, nope
        recenterToggleButton.setSelected(false);
    }// GEN-LAST:event_zoomIntoggleButtonActionPerformed

    private void aboutMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_aboutMenuItemActionPerformed
    {// GEN-HEADEREND:event_aboutMenuItemActionPerformed
     // Show about menu
        AboutDialog ad = new AboutDialog(versionStringJOreSatTrak, this,
                "JSatTrak " + versionString.replaceAll("\\s+", " ").trim(),
                gov.nasa.worldwind.Version.getVersion(),
                getOrekitVersion());

        setLookandFeel(ad);

        ad.setVisible(true);
    }// GEN-LAST:event_aboutMenuItemActionPerformed

    private String getOrekitVersion() {
        try (java.io.InputStream in = getClass()
                .getResourceAsStream("/META-INF/maven/org.orekit/orekit/pom.properties")) {
            if (in != null) {
                java.util.Properties props = new java.util.Properties();
                props.load(in);
                String version = props.getProperty("version");
                if (version != null && !version.isBlank()) {
                    return "Orekit " + version.trim();
                }
            }
        } catch (java.io.IOException ignored) {
        }
        return "Orekit";
    }

    private void localTimeZoneCheckBoxActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_localTimeZoneCheckBoxActionPerformed

        // Set the formatting timezone
        if (localTimeZoneCheckBox.isSelected()) {
            // local time zone
            currentJulianDate.setTzStringFormat(localTZ);
            // epoch
            scenarioEpochDate.setTzStringFormat(localTZ);
        } else {
            // UTC
            currentJulianDate.setTzStringFormat(TimeZone.getTimeZone("UTC"));
            // epoch
            scenarioEpochDate.setTzStringFormat(TimeZone.getTimeZone("UTC"));
        }

        // update date box:
        dateTextField.setText(currentJulianDate.getDateTimeStr());
        refreshLiveAwarenessFrameDisplay();

    }// GEN-LAST:event_localTimeZoneCheckBoxActionPerformed

    private void dateTextFieldActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_dateTextFieldActionPerformed
    {// GEN-HEADEREND:event_dateTextFieldActionPerformed
     // save old time
        double prevJulDate = currentJulianDate.getJulianDate();

        // enter hit in date/time box...
        System.out.println("Date Time Changed");

        GregorianCalendar currentTimeDate = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        // or
        // GregorianCalendar currentTimeDate = new GregorianCalendar();

        boolean dateAccepted = true; // assume date valid at first
        try {
            currentTimeDate.setTime(dateformatShort1.parse(dateTextField.getText()));
            dateTextField.setText(dateformat.format(currentTimeDate.getTime()));
        } catch (Exception e2) {
            try {
                // try reading without the milliseconds
                currentTimeDate.setTime(dateformatShort2.parse(dateTextField.getText()));
                dateTextField.setText(dateformat.format(currentTimeDate.getTime()));
            } catch (Exception e3) {
                // bad date input put back the old date string
                dateTextField.setText(dateformat.format(currentTimeDate.getTime()));
                dateAccepted = false;
                System.out.println(" -- Rejected");
            } // catch 2

        } // catch 1

        if (dateAccepted) {
            // date entered was good...
            System.out.println(" -- Accepted");

            // save
            currentJulianDate.set(currentTimeDate.getTimeInMillis());
            // currentJulianDate.set(currentTimeDate.get(Calendar.YEAR),
            // currentTimeDate.get(Calendar.MONTH),
            // currentTimeDate.get(Calendar.DATE),
            // currentTimeDate.get(Calendar.HOUR_OF_DAY),
            // currentTimeDate.get(Calendar.MINUTE),
            // currentTimeDate.get(Calendar.SECOND));

            // check that time change wasn't too great for resetting ground track
            double timeDiffDays = Math.abs(currentJulianDate.getJulianDate() - prevJulDate); // in days
            checkTimeDiffResetGroundTracks(timeDiffDays);

            // update maps ----------------
            // set animation direction = 0
            currentPlayDirection = 0;
            // update graphics
            updateTime();

        } // if date accepted

    }// GEN-LAST:event_dateTextFieldActionPerformed

    private void decementTimeStepButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_decementTimeStepButtonActionPerformed
    {// GEN-HEADEREND:event_decementTimeStepButtonActionPerformed
        currentTimeStepSpeedIndex--;
        updateTimeStepsDataGUI();
    }// GEN-LAST:event_decementTimeStepButtonActionPerformed

    private void incrementTimeStepButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_incrementTimeStepButtonActionPerformed
    {// GEN-HEADEREND:event_incrementTimeStepButtonActionPerformed

        currentTimeStepSpeedIndex++;
        updateTimeStepsDataGUI();

    }// GEN-LAST:event_incrementTimeStepButtonActionPerformed

    // updates timestep data and GUI based on current currentTimeStepSpeedIndex
    private void updateTimeStepsDataGUI() {
        // bounds checking
        if (currentTimeStepSpeedIndex > (timeStepSpeeds.length - 1)) {
            currentTimeStepSpeedIndex = (timeStepSpeeds.length - 1);
        } else if (currentTimeStepSpeedIndex < 0) {
            currentTimeStepSpeedIndex = 0;
        }

        double speedInSec = timeStepSpeeds[currentTimeStepSpeedIndex];

        timeStepLabel.setText("" + speedInSec);

        animationSimStepSeconds = speedInSec; // seconds to days
    }

    private void resetTimeButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_resetTimeButtonActionPerformed
    {// GEN-HEADEREND:event_resetTimeButtonActionPerformed
     // save old time
        double prevJulDate = currentJulianDate.getJulianDate();

        // set/update current time to current time
        if (epochTimeEqualsCurrentTime) {
            // update to current time
            currentJulianDate.update2CurrentTime(); // update();// = getCurrentJulianDate(); // ini time
        } else {
            // update to epoch
            currentJulianDate.set(scenarioEpochDate.getCurrentGregorianCalendar().getTimeInMillis());
        }
        // check to see if large time jump occured
        double timeDiffDays = Math.abs(currentJulianDate.getJulianDate() - prevJulDate); // in days
        checkTimeDiffResetGroundTracks(timeDiffDays);

        // set animation direction = 0
        currentPlayDirection = 0;
        // update graphics
        updateTime();
    }// GEN-LAST:event_resetTimeButtonActionPerformed

    private void playBackButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_playBackButtonActionPerformed
    {// GEN-HEADEREND:event_playBackButtonActionPerformed
        currentPlayDirection = -1; // backwards
        runAnimation();
    }// GEN-LAST:event_playBackButtonActionPerformed

    private void stepBackButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_stepBackButtonActionPerformed
    {// GEN-HEADEREND:event_stepBackButtonActionPerformed
        currentPlayDirection = -1; // backward in time
        updateTime();
    }// GEN-LAST:event_stepBackButtonActionPerformed

    private void playButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_playButtonActionPerformed
    {// GEN-HEADEREND:event_playButtonActionPerformed
     // currentPlayDirection = 1; // forwards
     // runAnimation(); // perform animation
        playScenario();
    }// GEN-LAST:event_playButtonActionPerformed

    /**
     * play the scenario forward in time.
     */
    public void playScenario() {
        currentPlayDirection = 1; // forwards
        runAnimation(); // perform animation
    } // playScenario

    private void runAnimation() {
        // useses globally set animation direction and starts animation
        playButton.setEnabled(false);
        stepForwardTimeButton.setEnabled(false);
        stepBackButton.setEnabled(false);
        playBackButton.setEnabled(false);
        resetTimeButton.setEnabled(false);

        stopHit = false;
        // Create a timer.
        lastFPSms = System.currentTimeMillis();
        playTimer = new Timer(animationRefreshRateMs, new ActionListener() {
            public void actionPerformed(ActionEvent evt) {
                // take one time step in the aimation
                updateTime(); // animate
                long stopTime = System.currentTimeMillis();

                fpsAnimation = 1.0 / ((stopTime - lastFPSms) / 1000.0); // fps calculation
                lastFPSms = stopTime;
                // goal FPS:
                // fpsAnimation = 1.0 / (animationRefreshRateMs/1000.0);

                if (stopHit) {
                    playTimer.stop();
                    resetAnimationIcons();
                }

                // SEG - if update took a long time reduce the timers repeat interval

            }
        });
        playTimer.setRepeats(true);
        playTimer.start();
    } // runAnimation

    public void resetAnimationIcons() {
        if (realTimeModeCheckBox.isSelected()) {
            // real time mode
            playButton.setEnabled(true);
            stepForwardTimeButton.setEnabled(true);
            stepBackButton.setEnabled(false);
            playBackButton.setEnabled(false);
            resetTimeButton.setEnabled(false);
        } else { // non-real time mode
            playButton.setEnabled(true);
            stepForwardTimeButton.setEnabled(true);
            stepBackButton.setEnabled(true);
            playBackButton.setEnabled(true);
            resetTimeButton.setEnabled(true);
        }

    } // resetAnimationIcons

    // input change in time in days, checks to see if ground tracks need to be
    // updated
    public void checkTimeDiffResetGroundTracks(double timeDiffDays) {
        if (timeDiffDays > 91.0 / 1440.0) {
            // big time jump
            for (AbstractSatellite sat : satHash.values()) {
                if (sat.getShowGroundTrack() && (sat.getPeriod() <= (timeDiffDays * 24.0 * 60.0))) {
                    sat.setGroundTrackIni2False();
                    // System.out.println(sat.getName() +" - Groundtrack Iniated");
                }
            }
        }
    } // checkTimeDiffResetGroundTracks

    private void stopButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_stopButtonActionPerformed
    {// GEN-HEADEREND:event_stopButtonActionPerformed
     // TODO add your handling code here:
        stopAnimation();
    }// GEN-LAST:event_stopButtonActionPerformed

    public void stopAnimation() {
        stopHit = true; // set flag for next animation step
    }

    private void realTimeModeCheckBoxActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_realTimeModeCheckBoxActionPerformed
    {// GEN-HEADEREND:event_realTimeModeCheckBoxActionPerformed

        // first stop animating if animation is in progress
        stopAnimation();

        // turn on/off needed icons
        if (realTimeModeCheckBox.isSelected()) {
            // real time is on
            resetTimeButton.setEnabled(false);
            playBackButton.setEnabled(false);
            stepBackButton.setEnabled(false);

            animationRefreshRateMs = realTimeAnimationRefreshRateMs; // set real time refresh rate
        } else {
            // real time turned off
            resetTimeButton.setEnabled(true);
            playBackButton.setEnabled(true);
            stepBackButton.setEnabled(true);

            animationRefreshRateMs = nonRealTimeAnimationRefreshRateMs; // non real time refresh rate
        }

        refreshLiveAwarenessFrameDisplay();

    }// GEN-LAST:event_realTimeModeCheckBoxActionPerformed

    private void stepForwardTimeButtonActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_stepForwardTimeButtonActionPerformed
    {// GEN-HEADEREND:event_stepForwardTimeButtonActionPerformed
        currentPlayDirection = 1; // forward in time
        updateTime();
    }// GEN-LAST:event_stepForwardTimeButtonActionPerformed

    private void new2DWindowMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_new2DWindowMenuItemActionPerformed
    {// GEN-HEADEREND:event_new2DWindowMenuItemActionPerformed

        createNew2dWindow();

    }// GEN-LAST:event_new2DWindowMenuItemActionPerformed

    private JInternalFrame createNew2dWindow() {

        // create 2D Earth Panel:
        // J2DEarthPanel newPanel = new J2DEarthPanel(satHash);
        J2DEarthPanel newPanel = new J2DEarthPanel(satHash, gsHash, zoomIntoggleButton, zoomOuttoggleButton,
                recenterToggleButton, currentJulianDate, sun, this);
        if (liveAwarenessService != null) {
            newPanel.setAwarenessService(liveAwarenessService);
        }
        if (gnssAwarenessService != null) {
            newPanel.setGnssAwarenessService(gnssAwarenessService);
        }
        if (gnssGeometryService != null) {
            newPanel.setGnssGeometryService(gnssGeometryService);
        }
        if (gnssStationService != null) {
            newPanel.setGnssStationService(gnssStationService);
        }
        if (gnssIonosphereService != null) {
            newPanel.setGnssIonosphereService(gnssIonosphereService);
        }
        if (gnssSbasService != null) {
            newPanel.setGnssSbasService(gnssSbasService);
        }

        twoDWindowCount++;
        String windowName = "2D Earth Window - " + twoDWindowCount;
        newPanel.setName(windowName);
        twoDWindowVec.add(newPanel);

        // create new internal frame window
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        iframe.setContentPane(newPanel);
        iframe.setSize(600, 350);
        iframe.setLocation(5, 5);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

        return iframe; // return it if the user wants to set properties
    }

    public JInternalFrame createNew2dPolarWindow() {
        J2DPolarEarthPanel newPanel = new J2DPolarEarthPanel(satHash, gsHash, zoomIntoggleButton, zoomOuttoggleButton,
                recenterToggleButton, currentJulianDate, sun, this);
        if (liveAwarenessService != null) {
            newPanel.setAwarenessService(liveAwarenessService);
        }
        if (gnssAwarenessService != null) {
            newPanel.setGnssAwarenessService(gnssAwarenessService);
        }
        if (gnssGeometryService != null) {
            newPanel.setGnssGeometryService(gnssGeometryService);
        }
        if (gnssStationService != null) {
            newPanel.setGnssStationService(gnssStationService);
        }
        if (gnssIonosphereService != null) {
            newPanel.setGnssIonosphereService(gnssIonosphereService);
        }
        if (gnssSbasService != null) {
            newPanel.setGnssSbasService(gnssSbasService);
        }

        twoDPolarWindowCount++;
        String windowName = "2D Polar Window - " + twoDPolarWindowCount;
        newPanel.setName(windowName);
        twoDPolarWindowVec.add(newPanel);

        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);
        iframe.setContentPane(newPanel);
        iframe.setSize(450, 470);
        iframe.setLocation(25, 25);
        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));
        iframe.addInternalFrameListener(this);
        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

        return iframe;
    }

    /**
     * Opens or reconfigures a 3D Earth Window in Ground Station to Satellite
     * viewport mode
     * for the specified Ground Station and Satellite.
     *
     * @param gsName  Ground Station name
     * @param satName Satellite name
     */
    public void open3dGsToSatWindow(String gsName, String satName) {
        if (gsName == null || satName == null) {
            return;
        }
        jsattrak.utilities.J3DEarthComponent targetPanel = null;
        if (!threeDInternalWindowVec.isEmpty()) {
            targetPanel = threeDInternalWindowVec.lastElement();
        } else if (!threeDWindowVec.isEmpty()) {
            targetPanel = threeDWindowVec.lastElement();
        } else {
            JInternalFrame iframe = createNew3DInternalWindow();
            if (iframe != null && iframe.getContentPane() instanceof jsattrak.utilities.J3DEarthComponent) {
                targetPanel = (jsattrak.utilities.J3DEarthComponent) iframe.getContentPane();
            }
        }

        if (targetPanel != null) {
            targetPanel.setGsToSatGroundStation(gsName);
            targetPanel.setGsToSatSatellite(satName);
            targetPanel.setGsToSatClampToHorizon(true);
            targetPanel.setGsToSatShowHud(true);
            targetPanel.setGsToSatViewMode(true);
            forceRepainting(false);
        }
    }

    private JInternalFrame createNew3DInternalWindow() {
        threeDInternalWindowCount++;
        String windowName = "3D Earth Window - " + threeDInternalWindowCount;

        // create new internal frame window
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        // create 3D Earth Panel:
        J3DEarthInternalPanel newPanel = new J3DEarthInternalPanel(iframe, satHash, gsHash, currentJulianDate.getMJD(),
                this);
        if (liveAwarenessService != null) {
            newPanel.setAwarenessService(liveAwarenessService);
        }
        if (gnssAwarenessService != null) {
            newPanel.setGnssAwarenessService(gnssAwarenessService);
        }
        if (gnssGeometryService != null) {
            newPanel.setGnssGeometryService(gnssGeometryService);
        }
        if (gnssStationService != null) {
            newPanel.setGnssStationService(gnssStationService);
        }
        if (gnssIonosphereService != null) {
            newPanel.setGnssIonosphereService(gnssIonosphereService);
        }
        if (gnssSbasService != null) {
            newPanel.setGnssSbasService(gnssSbasService);
        }
        threeDInternalWindowVec.add(newPanel); // add to vector

        // frame size
        iframe.setContentPane(newPanel);
        iframe.setSize(400, 350);
        Point p = this.getLocation();
        iframe.setLocation(p.x + 15, p.y + 95);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // iframe.pack(); // makes wwj slow

        iframe.setVisible(true);

        threeDWorking = true;
        update3Dconfig();

        addInternalFrame(iframe); // add to window-- need to add coordinates!!

        // return iframe; // return it if the user wants to set properties

        // satBrowser.setVisible(true); // show window

        newPanel.setFocusWWJ(); // make wwj respond to keyboard clicks

        return iframe;
    }

    // private JInternalFrame createNew3dWindow()
    public JDialog createNew3dWindow() {
        threeDWindowCount++;
        String windowName = "3D Earth Window - " + threeDWindowCount;

        // create new internal frame window
        // JInternalFrame iframe = new JInternalFrame(windowName,true,true,true,true);
        // JFrame iframe = new JFrame(windowName);
        JDialog iframe = new JDialog(this, windowName, false); // parent, title, modal

        // create 3D Earth Panel:
        J3DEarthPanel newPanel = new J3DEarthPanel(iframe, satHash, gsHash, currentJulianDate.getMJD(), this);
        if (liveAwarenessService != null) {
            newPanel.setAwarenessService(liveAwarenessService);
        }
        if (gnssAwarenessService != null) {
            newPanel.setGnssAwarenessService(gnssAwarenessService);
        }
        if (gnssGeometryService != null) {
            newPanel.setGnssGeometryService(gnssGeometryService);
        }
        if (gnssStationService != null) {
            newPanel.setGnssStationService(gnssStationService);
        }
        if (gnssIonosphereService != null) {
            newPanel.setGnssIonosphereService(gnssIonosphereService);
        }
        if (gnssSbasService != null) {
            newPanel.setGnssSbasService(gnssSbasService);
        }
        threeDWindowVec.add(newPanel); // add to vector

        iframe.setContentPane(newPanel);
        iframe.setSize(400, 350);
        Point p = this.getLocation();
        iframe.setLocation(p.x + 15, p.y + 95);

        // add close action listener -- to remove window from hash
        iframe.addWindowListener(this);

        // set icon
        iframe.setIconImage(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        ////// SEG 23 March 2009 ///////////////////////////////
        // Check look and feel to see if this JDialog should have a deocrated window
        boolean canBeDecoratedByLAF = UIManager.getLookAndFeel().getSupportsWindowDecorations();
        if (canBeDecoratedByLAF != iframe.isUndecorated()) {
            // boolean wasVisible = iframe.isVisible();
            // iframe.setVisible(false);
            iframe.dispose();
            if (!canBeDecoratedByLAF) // || wasOriginallyDecoratedByOS
            {
                // see the java docs under the method
                // JFrame.setDefaultLookAndFeelDecorated(boolean
                // value) for description of these 2 lines:
                iframe.setUndecorated(false);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.NONE);

            } else {
                iframe.setUndecorated(true);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.FRAME);
            }
        }
        ///////////////////////////////// window decoration check

        iframe.setVisible(true);

        threeDWorking = true;
        update3Dconfig();

        return iframe; // return it if the user wants to set properties

    } // new 3d window

    public void update3Dconfig() {
        // update the GUI based on info about if 3D is working
        if (threeDWorking) {
            new3DwindowMenu.setEnabled(true);
        } else // not working
        {
            new3DwindowMenu.setEnabled(false);
        }
    } // update3Dconfig

    // update time and take an anmiation step
    public void updateTime() {
        // save old time
        double prevJulDate = currentJulianDate.getJulianDate();

        // Get current simulation time!
        if (realTimeModeCheckBox.isSelected()) {
            // real time mode -- just use real time

            // Get current time in GMT
            // calculate current Juilian Date, update to current time
            currentJulianDate.update2CurrentTime(); // update();// = getCurrentJulianDate();

        } else {
            // non-real time mode add fraction of time to current jul date
            // currentJulianDate += currentPlayDirection*animationSimStepDays;
            currentJulianDate.addSeconds(currentPlayDirection * animationSimStepSeconds);
        }

        // update sun position
        sun.setCurrentMJD(currentJulianDate.getMJD());
        // DEBUG:
        // double [] sunPos = sun.getCurrentPositionJ2K();
        // System.out.println("Sun Pos(J2K) - Date (MJD): " + currentJulianDate.getMJD()
        // + ", <x,y,z> < " +sunPos[0] +", " +sunPos[1] +", "+sunPos[2] +" >");
        // sunPos = sun.getCurrentPositionMOD();
        // System.out.println("Sun Pos(MOD) - Date (MJD): " + currentJulianDate.getMJD()
        // + ", <x,y,z> < " +sunPos[0] +", " +sunPos[1] +", "+sunPos[2] +" >");
        // double[] llaTemp = GeoFunctions.GeodeticJulDate( sun.getCurrentPositionMOD()
        // ,currentJulianDate.getJulianDate());
        // // sun.getCurrentPositionMOD()
        // //double[] llaTemp = GeoFunctions.GeodeticJulDate( new double[]
        // {-1.400954880970050E+08, 5.168955443226393E+07 , 2.240975286312218E+07}
        // ,currentJulianDate.getJDN());
        // // 01 Sep 2007 00:00:00.000 UTC
        // System.out.println("Sun lat/long : " + llaTemp[0]*180.0/Math.PI + " , " +
        // llaTemp[1]*180.0/Math.PI);

        // if time jumps by more than 91 minutes check period of sat to see if
        // ground tracks need to be updated
        double timeDiffDays = Math.abs(currentJulianDate.getJulianDate() - prevJulDate); // in days
        checkTimeDiffResetGroundTracks(timeDiffDays);

        // update date box:
        dateTextField.setText(currentJulianDate.getDateTimeStr());// String.format("%tc",cal) );

        // now propogate all satellites to the current time
        for (AbstractSatellite sat : satHash.values()) {
            sat.propogate2JulDate(currentJulianDate.getJulianDate());
        } // propgate each sat

        // update ground stations to the current time
        for (GroundStation gs : gsHash.values()) {
            gs.setCurrentJulianDate(currentJulianDate.getJulianDate());

            // test look angles
            // SatelliteProps sp= satHash.get("ISS (ZARYA) ");
            // double[] aer = gs.calculate_AER(sp.getJ2000Position());
            //
            // System.out.println("AER: " + aer[0] + ", " + aer[1] + ", " + aer[2]);

        } // propgate each sat

        // update times in 3D windows
        long simEpochMillis = currentJulianDate.getTimeInMillis();
        if (gnssStationService != null) {
            gnssStationService.updateSimEpochMillis(simEpochMillis, isRealTimeMode());
        }
        if (gnssIonosphereService != null) {
            gnssIonosphereService.updateSimEpochMillis(simEpochMillis, isRealTimeMode());
        }
        if (gnssSbasService != null) {
            gnssSbasService.updateSimEpochMillis(simEpochMillis, isRealTimeMode());
        }
        boolean refresh3dGnss = gnssAwarenessService != null
                && (lastGnssEpochMillis == Long.MIN_VALUE
                        || gnssAwarenessService.hasCrossedNoticeBoundary(lastGnssEpochMillis, simEpochMillis));
        lastGnssEpochMillis = simEpochMillis;
        for (J3DEarthPanel threeDPanel : threeDWindowVec) {
            threeDPanel.setMJD(currentJulianDate.getMJD());
            if (refresh3dGnss) {
                threeDPanel.refreshGnssOverlay(simEpochMillis);
                threeDPanel.refreshGnssDopHeatmap(simEpochMillis);
                threeDPanel.refreshSbasAugmentation();
            }
        }
        for (J3DEarthInternalPanel threeDPanel : threeDInternalWindowVec) {
            threeDPanel.setMJD(currentJulianDate.getMJD());
            if (refresh3dGnss) {
                threeDPanel.refreshGnssOverlay(simEpochMillis);
                threeDPanel.refreshGnssDopHeatmap(simEpochMillis);
                threeDPanel.refreshSbasAugmentation();
            }
        }

        // update any other time dependant objects
        for (JSatTrakTimeDependent tdo : timeDependentObjects) {
            if (tdo != null) {
                tdo.updateTime(currentJulianDate, satHash, gsHash);
            }
        }

        forceRepainting(); // repaint 2d/3d earth

        // update any satellite property window that is open
        for (SatPropertyPanel satP : satPropWindowVec) {
            satP.updateProperties();
        }

        // update Tracking windows
        for (JTrackingPanel tp : trackingWindowVec) {
            tp.updateTime(currentJulianDate.getDateTimeStr());
        }

        // refresh Live Awareness hub display (without network I/O)
        refreshLiveAwarenessFrameDisplay();

    } // update time

    public Time getCurrentJulianDay() {
        return currentJulianDate;
    }

    public void forceRepainting() {
        // force repainting of all 2D windows
        for (J2DEarthPanel twoDPanel : twoDWindowVec) {
            twoDPanel.repaint();
        }
        for (J2DPolarEarthPanel twoDPolarPanel : twoDPolarWindowVec) {
            twoDPolarPanel.repaint();
        }

        // repaint 3D windows
        for (J3DEarthPanel threeDPanel : threeDWindowVec) {
            threeDPanel.repaintWWJ();
        }
        for (J3DEarthInternalPanel threeDPanel : threeDInternalWindowVec) {
            threeDPanel.repaintWWJ();
        }

    }// forceRepainting

    public void forceRepainting(boolean updateMapsData) {
        if (updateMapsData) {
            // update maps ----------------
            // set animation direction = 0
            currentPlayDirection = 0;
            // update graphics
            updateTime();
        } else {
            // just do a normal update -- don't regenerate data
            forceRepainting();
        }
    } // forceRepainting

    public double getCurrentJulTime() {
        return currentJulianDate.getJulianDate();
    }

    private void showSatBrowserActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_showSatBrowserActionPerformed
    {// GEN-HEADEREND:event_showSatBrowserActionPerformed
        showSatBrowserInternalFrame();
    }// GEN-LAST:event_showSatBrowserActionPerformed

    public void showSatBrowserInternalFrame() {
        // // show satellite browser window
        // JSatBrowser satBrowser = new JSatBrowser(this, false, this); // non-modal
        // version
        //
        // // create new internal frame window
        // String windowName = "Satellite Browser";
        // JInternalFrame iframe = new JInternalFrame(windowName,true,true,true,true);
        //
        // iframe.setContentPane( satBrowser.getContentPane() );
        //
        // if(satBrowser.getJMenuBar() != null)
        // {
        // iframe.setJMenuBar(satBrowser.getJMenuBar()); // get menu bar too! (if there
        // is one)
        // }

        // NEW WAY
        JInternalFrame iframe = new JSatBrowserInternalFrame(this, this);

        iframe.setSize(261, 450); // w,h
        iframe.setLocation(5, 5);

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

    } // showsatBrowserInternalFrame

    private void tleLoaderMenuItemActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_tleLoaderMenuItemActionPerformed

        String windowName = "TLE Downloader";

        // create new internal frame window
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        TleDownloaderPanel newPanel = new TleDownloaderPanel(this, iframe);

        iframe.setContentPane(newPanel); // set contents pane
        iframe.setSize(375, 230); // set size w,h

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        iframe.setVisible(true);
        addInternalFrame(iframe);

    }// GEN-LAST:event_tleLoaderMenuItemActionPerformed

    private void newInternal3DWindowMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_newInternal3DWindowMenuItemActionPerformed
    {// GEN-HEADEREND:event_newInternal3DWindowMenuItemActionPerformed

        // Easter Egg Sorta -- holding the control key while opening a 3D window opens
        // the window in a dialog - though window is not saved
        // the dialog version uses a faster WWJ rendering class!!!
        if (evt.getModifiers() == 18) // 18 = control key held down (for win at least!) this could be problematic
        {
            createNew3dWindow();
            return;
        }

        // create new window
        createNew3DInternalWindow();

    }// GEN-LAST:event_newInternal3DWindowMenuItemActionPerformed

    private void showGSBrowserMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_showGSBrowserMenuItemActionPerformed
    {// GEN-HEADEREND:event_showGSBrowserMenuItemActionPerformed
        showGSBrowserInternalFrame();
    }// GEN-LAST:event_showGSBrowserMenuItemActionPerformed

    private void trackToolMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_trackToolMenuItemActionPerformed
    {// GEN-HEADEREND:event_trackToolMenuItemActionPerformed
        openTrackingToolSelectorWindow();
    }// GEN-LAST:event_trackToolMenuItemActionPerformed

    private void newExternal3DWindowMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_newExternal3DWindowMenuItemActionPerformed
    {// GEN-HEADEREND:event_newExternal3DWindowMenuItemActionPerformed
        createNew3dWindow();
    }// GEN-LAST:event_newExternal3DWindowMenuItemActionPerformed

    private void consoleMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_consoleMenuItemActionPerformed
    {// GEN-HEADEREND:event_consoleMenuItemActionPerformed
        console.setVisible(true);
    }// GEN-LAST:event_consoleMenuItemActionPerformed

    private void commandShellMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_commandShellMenuItemActionPerformed
    {// GEN-HEADEREND:event_commandShellMenuItemActionPerformed

        JDialog iframe = new JDialog(this, "Command Shell", false); // parent, title, modal

        // create 3D Earth Panel:

        iframe.setContentPane(commandConsole);

        iframe.setSize(450, 250);
        Point p = this.getLocation();
        iframe.setLocation(p.x + 15, p.y + 95);
        iframe.addWindowListener(this);

        iframe.setVisible(true);

        // set menu item to disabled
        commandShellMenuItem.setEnabled(false);

    }// GEN-LAST:event_commandShellMenuItemActionPerformed

    private void commandShellDesktopMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_commandShellDesktopMenuItemActionPerformed
    {// GEN-HEADEREND:event_commandShellDesktopMenuItemActionPerformed
     // open the command desktop - all kinds of freatures for editing/testing scripts
     // and a class browser
        try {
            beanShellInterp.eval("desktop();");
        } catch (Exception e) {
        }
    }// GEN-LAST:event_commandShellDesktopMenuItemActionPerformed

    private void commandServerMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_commandServerMenuItemActionPerformed
    {// GEN-HEADEREND:event_commandServerMenuItemActionPerformed
     // open a command server
        GuiServer guiServer = new GuiServer(beanShellInterp);
        // setLookandFeel(guiServer);
        guiServer.setVisible(true);
    }// GEN-LAST:event_commandServerMenuItemActionPerformed

    private void commandClientMenuItemActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_commandClientMenuItemActionPerformed
    {// GEN-HEADEREND:event_commandClientMenuItemActionPerformed
        CommandClientGUI client = new CommandClientGUI();
        // setLookandFeel(client);
        client.setVisible(true);
    }// GEN-LAST:event_commandClientMenuItemActionPerformed

    private void openGSbrowserActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_openGSbrowserActionPerformed
    {// GEN-HEADEREND:event_openGSbrowserActionPerformed
        showGSBrowserInternalFrame();
    }// GEN-LAST:event_openGSbrowserActionPerformed

    private void createMovieButtonActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_createMovieButtonActionPerformed
        JCreateMovieDialog panel;

        // figure out what window is selected (if any), get location on screen / width /
        // height

        // if no frames are selected - use entire application as component
        if (mainDesktopPane.getSelectedFrame() == null) {
            panel = new JCreateMovieDialog(this, false, this.getContentPane(), this, "JSatTrak App");
        } else if (mainDesktopPane.getSelectedFrame().getContentPane() instanceof J3DEarthComponent) { // 3d window

            panel = new JCreateMovieDialog(this, false,
                    (J3DEarthComponent) mainDesktopPane.getSelectedFrame().getContentPane(), this);
        } else if (mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DEarthPanel) { // if a 2d window

            panel = new JCreateMovieDialog(this, false,
                    (J2DEarthPanel) mainDesktopPane.getSelectedFrame().getContentPane(), this);
        } else if (mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DPolarEarthPanel) { // if a 2d polar
                                                                                                        // window

            panel = new JCreateMovieDialog(this, false,
                    mainDesktopPane.getSelectedFrame().getContentPane(), this,
                    mainDesktopPane.getSelectedFrame().getContentPane().getName());
        } else // default container
        {
            panel = new JCreateMovieDialog(this, false, mainDesktopPane.getSelectedFrame().getContentPane(), this,
                    mainDesktopPane.getSelectedFrame().getName());
        }

        Point p = this.getLocationOnScreen();
        panel.setLocation(p.x + 15, p.y + 55);
        setLookandFeel(panel);
        panel.setVisible(true);
    }// GEN-LAST:event_createMovieButtonActionPerformed

    private void utilitiesMenuActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_utilitiesMenuActionPerformed

    }// GEN-LAST:event_utilitiesMenuActionPerformed

    private void movieWholeAppMenuItemActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_movieWholeAppMenuItemActionPerformed
        JCreateMovieDialog panel = new JCreateMovieDialog(this, false, this.getContentPane(), this, "JSatTrak App");

        Point p = this.getLocationOnScreen();
        panel.setLocation(p.x + 15, p.y + 55);
        setLookandFeel(panel);
        panel.setVisible(true);
    }// GEN-LAST:event_movieWholeAppMenuItemActionPerformed

    private void coverageMenuItemActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_coverageMenuItemActionPerformed

        // check if coverage anaylzer class is null -
        if (coverageAnalyzer == null) {
            coverageAnalyzer = new CoverageAnalyzer(currentJulianDate); // setup new analyzer
            // add coverage analyzer to time update objects
            timeDependentObjects.add(coverageAnalyzer); // add object to time updates

            // update the CA object in any 3D window currently opened
            for (J3DEarthInternalPanel panel : threeDInternalWindowVec) {
                panel.updateCoverageLayerObject(coverageAnalyzer);
            }
            for (J3DEarthPanel panel : threeDWindowVec) {
                panel.updateCoverageLayerObject(coverageAnalyzer);
            }
        }

        // show satellite browser window
        // JTrackingToolSelector trackingBrowser = new JTrackingToolSelector(satHash,
        // gsHash, this); // non-modal version
        JCoverageDialog coverageBrowser = new JCoverageDialog(coverageAnalyzer, currentJulianDate, this, satHash,
                twoDWindowVec);

        // create new internal frame window
        String windowName = "Coverage Analysis Options";
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        iframe.setContentPane(coverageBrowser);
        iframe.setSize(530 + 35, 330 + 85); // w,h
        iframe.setLocation(10, 10);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        coverageBrowser.setIframe(iframe);

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }
    }// GEN-LAST:event_coverageMenuItemActionPerformed

    private void toolbar3DWindowButtonActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_toolbar3DWindowButtonActionPerformed
        createNew3dWindow();
    }// GEN-LAST:event_toolbar3DWindowButtonActionPerformed

    private void lookFeelMenuItemActionPerformed(java.awt.event.ActionEvent evt) {// GEN-FIRST:event_lookFeelMenuItemActionPerformed
        LookAndFeelJDialog diag = new LookAndFeelJDialog(this, true);
        diag.setLocationRelativeTo(mainDesktopPane);
        setLookandFeel(diag);
        diag.setVisible(true);
    }// GEN-LAST:event_lookFeelMenuItemActionPerformed

    private void jMenuItem3ActionPerformed(java.awt.event.ActionEvent evt)// GEN-FIRST:event_jMenuItem3ActionPerformed
    {// GEN-HEADEREND:event_jMenuItem3ActionPerformed
     // 2D Window Full Screen

        // --- be sure that a 2D window is selected (if not show an error and return)
        if (mainDesktopPane.getSelectedFrame() == null
                || !(mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DEarthPanel)) {
            JOptionPane.showInternalMessageDialog(mainDesktopPane, "A 2D window must be selected.", "ERROR",
                    JOptionPane.ERROR_MESSAGE);
            return;
        } // 2D window check

        // a 2D window is selected -- next get the 2D panel:
        J2DEarthPanel panel = (J2DEarthPanel) mainDesktopPane.getSelectedFrame().getContentPane();

        new ToggleFullscreen2DWindow(GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice(), panel, panel);
        // mainDesktopPane.getSelectedFrame()

    }// GEN-LAST:event_jMenuItem3ActionPerformed

    public JTrackingPanel openTrackingToolSelectorWindow() {
        // show satellite browser window
        // JTrackingToolSelector trackingBrowser = new JTrackingToolSelector(satHash,
        // gsHash, this); // non-modal version
        JTrackingPanel trackingBrowser = new JTrackingPanel(satHash, gsHash, currentJulianDate.getDateTimeStr(),
                currentJulianDate, this);

        // add panel to vector for updates
        trackingWindowVec.add(trackingBrowser);

        // create new internal frame window
        String windowName = "Tracking Tool";
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        iframe.setContentPane(trackingBrowser);
        iframe.setSize(400 + 105, 320 + 55); // w,h
        iframe.setLocation(10, 10);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

        return trackingBrowser;

    } // openTrackingToolSelectorWindow

    public void showGSBrowserInternalFrame() {
        if (openGsBrowserFrame != null && !openGsBrowserFrame.isClosed() && openGsBrowser != null) {
            if (!openGsBrowserFrame.isVisible()) {
                openGsBrowserFrame.setVisible(true);
            }
            try {
                if (openGsBrowserFrame.isIcon()) {
                    openGsBrowserFrame.setIcon(false);
                }
                openGsBrowserFrame.moveToFront();
                openGsBrowserFrame.setSelected(true);
            } catch (PropertyVetoException ignored) {
            }
            return;
        }

        // create new internal frame window
        String windowName = "Ground Station Browser";
        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

        // show ground station browser window backed by shared repository
        GroundStationCatalogRepository repo = groundStationCatalogRepository != null
                ? groundStationCatalogRepository
                : GroundStationCatalogRepository.createDefault();
        JGroundStationBrowser gsBrowser = new JGroundStationBrowser(this, repo);
        this.openGsBrowser = gsBrowser;
        this.openGsBrowserFrame = iframe;
        this.lastLaunchPadEntries = loadLaunchApiPadsQuietly();

        iframe.setContentPane(gsBrowser);
        iframe.setSize(261, 380); // w,h
        iframe.setLocation(5, 5);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

    } // showGSBrowserInternalFrame

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JMenuItem aboutMenuItem;
    private javax.swing.JMenuItem closeMenuItem;
    private javax.swing.JMenuItem commandClientMenuItem;
    private javax.swing.JMenuItem commandServerMenuItem;
    private javax.swing.JMenuItem commandShellDesktopMenuItem;
    private javax.swing.JMenuItem commandShellMenuItem;
    private javax.swing.JMenuItem consoleMenuItem;
    private javax.swing.JMenuItem coverageMenuItem;
    private javax.swing.JButton createMovieButton;
    private javax.swing.JTextField dateTextField;
    private javax.swing.JButton decementTimeStepButton;
    private javax.swing.JPanel desktopPanel;
    private javax.swing.JScrollPane desktopScrollPane;
    private javax.swing.JMenuItem exitMenuItem;
    private javax.swing.JMenu fileMenu;
    private javax.swing.JMenu helpMenu;
    private javax.swing.JButton incrementTimeStepButton;
    private javax.swing.JLabel jLabel2;
    private javax.swing.JMenuBar jMenuBar1;
    private javax.swing.JMenuItem jMenuItem1;
    private javax.swing.JMenuItem jMenuItem2;
    private javax.swing.JMenuItem jMenuItem3;
    private javax.swing.JPanel jPanel3;
    private javax.swing.JSeparator jSeparator1;
    private javax.swing.JSeparator jSeparator10;
    private javax.swing.JSeparator jSeparator11;
    private javax.swing.JSeparator jSeparator2;
    private javax.swing.JSeparator jSeparator3;
    private javax.swing.JSeparator jSeparator4;
    private javax.swing.JSeparator jSeparator5;
    private javax.swing.JSeparator jSeparator6;
    private javax.swing.JSeparator jSeparator7;
    private javax.swing.JSeparator jSeparator8;
    private javax.swing.JSeparator jSeparator9;
    private javax.swing.JToolBar jToolBar;
    private javax.swing.JMenuItem liveAwarenessMenuItem;
    private javax.swing.JMenuItem liveDataSourcesMenuItem;
    private javax.swing.JMenuItem localTimeMenuItem;
    private javax.swing.JCheckBox localTimeZoneCheckBox;
    private javax.swing.JMenuItem lookFeelMenuItem;
    public javax.swing.JDesktopPane mainDesktopPane;
    private javax.swing.JMenuItem movieWholeAppMenuItem;
    private javax.swing.JMenuItem new2DWindowMenuItem;
    private javax.swing.JMenuItem new2DPolarWindowMenuItem;
    private javax.swing.JMenu new3DwindowMenu;
    private javax.swing.JMenuItem newExternal3DWindowMenuItem;
    private javax.swing.JMenuItem newInternal3DWindowMenuItem;
    private javax.swing.JMenuItem newMenuItem;
    private javax.swing.JMenuItem nonRealTimeMenuItem;
    private javax.swing.JButton openGSbrowser;
    private javax.swing.JButton openLiveAwarenessButton;
    private javax.swing.JMenuItem openMenuItem;
    private javax.swing.JButton openSatBrowserButton;
    private javax.swing.JButton playBackButton;
    private javax.swing.JButton playButton;
    private javax.swing.JMenu pluginMenu;
    private javax.swing.JMenuItem realTimeMenuItem;
    private javax.swing.JCheckBox realTimeModeCheckBox;
    private javax.swing.JToggleButton recenterToggleButton;
    private javax.swing.JButton resetTimeButton;
    private javax.swing.JInternalFrame satListInternalFrame;
    private javax.swing.JMenuItem saveAsMenuItem;
    private javax.swing.JButton saveButton;
    private javax.swing.JMenuItem saveMenuItem;
    private javax.swing.JButton screenShotButton;
    private javax.swing.JMenuItem showGSBrowserMenuItem;
    private javax.swing.JMenuItem showSatBrowser;
    private javax.swing.JMenu simMenu;
    private javax.swing.JMenuItem simPropMenuItem;
    private javax.swing.JLabel statusAnimationLabel;
    private javax.swing.JLabel statusLabel;
    private javax.swing.JPanel statusPanel;
    private javax.swing.JProgressBar statusProgressBar;
    private javax.swing.JButton stepBackButton;
    private javax.swing.JButton stepForwardTimeButton;
    private javax.swing.JButton stopButton;
    private javax.swing.JMenuItem sysPropsMenuItem;
    private javax.swing.JLabel timeStepLabel;
    private javax.swing.JMenuItem tleLoaderMenuItem;
    private javax.swing.JButton toolbar3DWindowButton;
    private javax.swing.JMenuItem trackToolMenuItem;
    private javax.swing.JMenuItem twoDwindowPropMenuItem;
    private javax.swing.JMenuItem utcTimeMenuItem;
    private javax.swing.JMenu utilitiesMenu;
    private javax.swing.JToggleButton zoomIntoggleButton;
    private javax.swing.JToggleButton zoomOuttoggleButton;
    // End of variables declaration//GEN-END:variables

    // Internal Window Frame Closing Listner
    public void internalFrameClosing(InternalFrameEvent e) {
    }

    public void internalFrameClosed(InternalFrameEvent e) {
        JInternalFrame closedFrame = (JInternalFrame) e.getSource();
        Container contentPane = closedFrame.getContentPane();
        if (closedFrame == liveAwarenessFrame) {
            liveAwarenessFrame = null;
            return;
        }
        if (closedFrame == openGsBrowserFrame || contentPane == openGsBrowser) {
            openGsBrowser = null;
            openGsBrowserFrame = null;
            return;
        }
        if (contentPane instanceof J2DEarthPanel closedEarthPanel) {
            closedEarthPanel.setAwarenessService(null);
            closedEarthPanel.setGnssAwarenessService(null);
            closedEarthPanel.setGnssGeometryService(null);
            closedEarthPanel.setGnssStationService(null);
            closedEarthPanel.setGnssIonosphereService(null);
            closedEarthPanel.setGnssSbasService(null);
            twoDWindowVec.remove(closedEarthPanel);
            return;
        }
        if (contentPane instanceof J2DPolarEarthPanel closedPolarPanel) {
            closedPolarPanel.setAwarenessService(null);
            closedPolarPanel.setGnssAwarenessService(null);
            closedPolarPanel.setGnssGeometryService(null);
            closedPolarPanel.setGnssStationService(null);
            closedPolarPanel.setGnssIonosphereService(null);
            closedPolarPanel.setGnssSbasService(null);
            twoDPolarWindowVec.remove(closedPolarPanel);
            return;
        }
        if (contentPane instanceof SatPropertyPanel closedPropPanel) {
            satPropWindowVec.remove(closedPropPanel);
            return;
        }
        if (contentPane instanceof SatSettingsPanel) {
            return;
        }
        if (contentPane instanceof J3DEarthInternalPanel closed3dPanel) {
            closed3dPanel.setGnssAwarenessService(null);
            closed3dPanel.setGnssGeometryService(null);
            closed3dPanel.setGnssStationService(null);
            closed3dPanel.setGnssIonosphereService(null);
            closed3dPanel.setGnssSbasService(null);
            closed3dPanel.dispose();
            threeDInternalWindowVec.remove(closed3dPanel);
            System.gc();
            return;
        }
        if (contentPane instanceof JTrackingPanel closedTrackingPanel) {
            trackingWindowVec.remove(closedTrackingPanel);
            System.gc();
        }
    } // internalFrameClosed

    public void internalFrameOpened(InternalFrameEvent e) {
    }

    public void internalFrameIconified(InternalFrameEvent e) {
    }

    public void internalFrameDeiconified(InternalFrameEvent e) {
    }

    public void internalFrameActivated(InternalFrameEvent e) {
    }

    public void internalFrameDeactivated(InternalFrameEvent e) {
    }

    void displayMessage(String prefix, InternalFrameEvent e) {
    }

    // overloaded addInternalFrame to default location
    public void addInternalFrame(JInternalFrame iframe) {
        addInternalFrame(iframe, 15, 15);
    }

    // add internal frame to desktop
    public void addInternalFrame(JInternalFrame iframe, int xloc, int yloc) {
        // add action listener
        iframe.addInternalFrameListener(this);

        iframe.setLocation(xloc, yloc); // set starting loc

        // add default icon
        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        iframe.setVisible(true);

        // add frame
        mainDesktopPane.add(iframe);

        // select new frame
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

        // Figure out which kind of internal frame was added, and add it to Vector
        try {
            // is it a satellite Propery window?
            SatPropertyPanel closedPropPanel = (SatPropertyPanel) (iframe.getContentPane());
            satPropWindowVec.add(closedPropPanel); // add it to the vector
            // init it
            closedPropPanel.updateProperties();
        } catch (Exception e) {
            // else somthing else
        }

    } // add InternalFrame

    public void updateTleDataInCurrentList() {
        // update TLE data in current list - used mostly after updating TLEs
        JSatBrowser newBrowswer = new JSatBrowser(this, false, this);
        Hashtable<String, TLE> tleHash = newBrowswer.getTleHash();

        for (AbstractSatellite sat : satHash.values()) {
            if (sat instanceof SatelliteTleSGP4) // if sat is a TLE/SGP4 sat
            {
                String name = sat.getName();
                TLE newTLE = tleHash.get(name);

                if (newTLE != null) {
                    sat.updateTleData(newTLE);
                }
            }

        } // propgate each sat

        forceRepainting(true); // fore repaint with update to all data

    } // updateTleDataInCurrentList

    public void addSat2ListByName(String satName) {
        // add sat to list if TLE exsits by name
        JSatBrowser newBrowswer = new JSatBrowser(this, false, this);

        Hashtable<String, TLE> tleHash = newBrowswer.getTleHash();

        TLE newTLE = tleHash.get(satName);

        if (newTLE != null) {
            // make sat prop object and add it to the list
            try {
                SatelliteTleSGP4 prop = new SatelliteTleSGP4(newTLE.getSatName(), newTLE.getLine1(), newTLE.getLine2());

                // add sat to list
                objListPanel.addSat2List(prop);
            } catch (Exception e) {
                // do nothing just ignore the bad satellite trying to be added (and don't add
                // it)
            }
        }

    } // addSat2ListByName

    // routine to do the screen capture:
    public void createScreenCapture() {
        try {
            // capture the whole screen
            // BufferedImage screencapture = new Robot().createScreenCapture(
            // new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()) );

            // just the framePanel // viewsTabbedPane frame3d
            Point pt = new Point();
            int width = 0;
            int height = 0;

            // figure out what window is selected (if any), get location on screen / width /
            // height
            if (mainDesktopPane.getSelectedFrame() == null) {
                JOptionPane.showInternalMessageDialog(mainDesktopPane,
                        "A window must be selected to perform a screenshot", "ERROR", JOptionPane.ERROR_MESSAGE);
                return;
            }
            pt = mainDesktopPane.getSelectedFrame().getContentPane().getLocationOnScreen();
            width = mainDesktopPane.getSelectedFrame().getContentPane().getWidth();
            height = mainDesktopPane.getSelectedFrame().getContentPane().getHeight();

            // if a 2d window was selected do a little more math to just get to map
            if (mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DEarthPanel) {
                // System.out.println("2D WINDOW");
                double aspectRatio = 2.0; // width/height
                int newWidth = 1, newHeight = 1;
                if (height != 0) {
                    if (width / height > aspectRatio) {
                        // label has larger aspect ratio, constraint by height
                        newHeight = height;
                        newWidth = (int) (height * aspectRatio);
                    } else {
                        // label has lower aspect ratio
                        newWidth = width;
                        newHeight = (int) (width * 1.0 / aspectRatio);
                    }

                    // changes in size
                    int deltaW = width - newWidth;
                    int deltaH = height - newHeight;

                    pt.y = pt.y + (int) (deltaH / 2.0);
                    pt.x = pt.x + (int) (deltaW / 2.0);

                    width = newWidth;
                    height = newHeight;
                } // find scale
            } // if 2D panel

            // not a possible size
            if (height <= 0 || width <= 0) {
                // no screen shot
                JOptionPane.showInternalMessageDialog(mainDesktopPane,
                        "A Screenshot was not possible - too small of size", "ERROR", JOptionPane.ERROR_MESSAGE);
                return;
            }

            // full app screen shot
            // BufferedImage screencapture = new Robot().createScreenCapture(
            // new Rectangle( mainFrame.getX()+viewsTabbedPane.getX(), mainFrame.getY(),
            // viewsTabbedPane.getWidth(), mainFrame.getHeight() ) );
            // scree shot of just window
            BufferedImage screencapture = new Robot().createScreenCapture(
                    new Rectangle(pt.x, pt.y, width, height));

            // Create a file chooser
            final JFileChooser fc = new JFileChooser();
            jsattrak.utilities.CustomFileFilter pngFilter = new jsattrak.utilities.CustomFileFilter("png", "*.png");
            fc.addChoosableFileFilter(pngFilter);
            jsattrak.utilities.CustomFileFilter jpgFilter = new jsattrak.utilities.CustomFileFilter("jpg", "*.jpg");
            fc.addChoosableFileFilter(jpgFilter);
            int returnVal = fc.showSaveDialog(this);

            if (returnVal == JFileChooser.APPROVE_OPTION) {
                File file = fc.getSelectedFile();

                String fileExtension = "png"; // default
                if (fc.getFileFilter() == pngFilter) {
                    fileExtension = "png";
                }
                if (fc.getFileFilter() == jpgFilter) {
                    fileExtension = "jpg";
                }

                String extension = getExtension(file);
                if (extension != null) {
                    fileExtension = extension;
                } else {
                    // append the extension
                    file = new File(file.getAbsolutePath() + "." + fileExtension);
                    // System.out.println("path="+file.getAbsolutePath());
                }

                // addMessagetoLog("Screenshot saved: " + file.getAbsolutePath());
                // save file
                // File file = new File("screencapture.png");
                // ImageIO.write(screencapture, fileExtension, file); // old way
                // System.out.println("Saved!" + fileExtension );

                // new way to save file -- better compression for jpg
                Exception e = SaveImageFile.saveImage(fileExtension, file, screencapture, 0.9f); // the last one is the
                                                                                                 // compression quality
                                                                                                 // (1=best)
                if (e != null) {
                    System.out.println("ERROR SCREEN CAPTURE:" + e.toString());
                    JOptionPane.showInternalMessageDialog(mainDesktopPane, "ERROR SCREEN CAPTURE:" + e.toString(),
                            "ERROR", JOptionPane.ERROR_MESSAGE);
                    return;
                }

            } else {
                // log.append("Open command cancelled by user." + newline);
            }

        } catch (Exception e4) {
            System.out.println("ERROR SCREEN CAPTURE:" + e4.toString());
            JOptionPane.showInternalMessageDialog(mainDesktopPane, "ERROR SCREEN CAPTURE:" + e4.toString(), "ERROR",
                    JOptionPane.ERROR_MESSAGE);
        }
    } // createScreenCapture

    public static String getExtension(File f) {
        String ext = null;
        String s = f.getName();
        int i = s.lastIndexOf('.');

        if (i > 0 && i < s.length() - 1) {
            ext = s.substring(i + 1).toLowerCase();
        }
        return ext;
    } // getExtension

    public void open2dWindowOptions() {
        if (mainDesktopPane.getSelectedFrame() != null
                && mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DPolarEarthPanel) {
            open2dPolarWindowOptions((J2DPolarEarthPanel) mainDesktopPane.getSelectedFrame().getContentPane());
            return;
        }

        if (mainDesktopPane.getSelectedFrame() == null
                || !(mainDesktopPane.getSelectedFrame().getContentPane() instanceof J2DEarthPanel)) {
            JOptionPane.showInternalMessageDialog(mainDesktopPane, "A 2D window must be selected.", "ERROR",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        // first check to make sure a 2D window is selected
        // if a 2d window was selected do a little more math to just get to map

        J2DEarthPanel panel = (J2DEarthPanel) mainDesktopPane.getSelectedFrame().getContentPane();

        Point pt = mainDesktopPane.getSelectedFrame().getLocation();

        TwoDViewPropertiesPanel propPanel = new TwoDViewPropertiesPanel(panel, this);

        // create new internal frame window
        JInternalFrame iframe = new JInternalFrame("2D Earth Window Prop.", true, true, true, true);

        iframe.setContentPane(propPanel);
        iframe.setSize(605, 377 + 30); // w, h
        iframe.setLocation(pt.x + 15, pt.y + 20);

        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));

        // save frame
        propPanel.setInternalFrame(iframe);

        // add close action listener -- to remove window from hash
        iframe.addInternalFrameListener(this);

        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }

    } // open2dWindowOptions

    public void open2dPolarWindowOptions(J2DPolarEarthPanel panel) {
        if (panel == null) {
            return;
        }
        Point pt = mainDesktopPane.getSelectedFrame() != null
                ? mainDesktopPane.getSelectedFrame().getLocation()
                : new Point(25, 25);

        TwoDPolarViewPropertiesPanel propPanel = new TwoDPolarViewPropertiesPanel(panel, this);
        JInternalFrame iframe = new JInternalFrame("2D Polar Window Prop.", true, true, true, true);
        iframe.setContentPane(propPanel);
        iframe.setSize(620, 410);
        iframe.setLocation(pt.x + 15, pt.y + 20);
        iframe.setFrameIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));
        propPanel.setInternalFrame(iframe);
        iframe.addInternalFrameListener(this);
        iframe.setVisible(true);
        mainDesktopPane.add(iframe);
        try {
            iframe.setSelected(true);
        } catch (java.beans.PropertyVetoException e) {
        }
    }

    public int getRealTimeAnimationRefreshRateMs() {
        return realTimeAnimationRefreshRateMs;
    }

    public void setRealTimeAnimationRefreshRateMs(int realTimeAnimationRefreshRateMs) {
        this.realTimeAnimationRefreshRateMs = realTimeAnimationRefreshRateMs;

        // set refresh rate
        if (realTimeModeCheckBox.isSelected()) {
            animationRefreshRateMs = realTimeAnimationRefreshRateMs; // set real time refresh rate
        } else {
            animationRefreshRateMs = nonRealTimeAnimationRefreshRateMs; // non real time refresh rate
        }

    }

    public int getNonRealTimeAnimationRefreshRateMs() {
        return nonRealTimeAnimationRefreshRateMs;
    }

    public void setNonRealTimeAnimationRefreshRateMs(int nonRealTimeAnimationRefreshRateMs) {
        this.nonRealTimeAnimationRefreshRateMs = nonRealTimeAnimationRefreshRateMs;

        // set refresh rate
        if (realTimeModeCheckBox.isSelected()) {
            animationRefreshRateMs = realTimeAnimationRefreshRateMs; // set real time refresh rate
        } else {
            animationRefreshRateMs = nonRealTimeAnimationRefreshRateMs; // non real time refresh rate
        }
    }

    public void saveApp(String fileName) {

        // testing for now, save the entire application that is running
        // Write to disk with FileOutputStream
        try {
            // Writing UTF-8 Encoded Data
            // BufferedWriter out = new BufferedWriter(new FileWriter(fileName));
            // Writer out = new BufferedWriter(new OutputStreamWriter(new
            // FileOutputStream(fileName), "UTF8"));
            // XStream xstream = new XStream();
            // out.write(xstream.toXML(new JstSaveClass(this)));
            // out.close();

            // SEG - added in version 4.0--- using zip format to save files, files are MUCH
            // SMALLER!
            // try writing to a zipped file
            ZipOutputStream zipOut = new ZipOutputStream(new FileOutputStream(fileName));
            XStream xstream = new XStream();

            // Add ZIP entry to output stream.
            zipOut.putNextEntry(new ZipEntry("JSatTrak.scenario"));

            xstream.toXML(new JstSaveClass(this), zipOut);

            zipOut.closeEntry();
            zipOut.close();

            setStatusMessage("Saved Scenario: " + fileName);

        } catch (Exception e) {
            e.printStackTrace();
            JOptionPane.showMessageDialog(this, "Error Saving File: " + e.toString(), "SAVE ERROR",
                    JOptionPane.ERROR_MESSAGE);
            setStatusMessage("Error Saving File: " + e.toString());
        }

    } // saveApp

    // returns if the scenario was actually closed
    public boolean closeScenario(boolean askIfSure) {
        // close scenario

        // make sure you want to close
        // JOptionPane.showMessageDialog(app, message, "ERROR",
        // JOptionPane.ERROR_MESSAGE);
        if (askIfSure) {
            int answer = JOptionPane.showConfirmDialog(this, "Are you sure you want to close the current scenario?",
                    "Close?", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);

            if (answer != JOptionPane.YES_OPTION) {
                return false; // don't close
            }
        }

        // clear satHash
        satHash.clear();
        gsHash.clear();

        // clear console
        console.clearMessages();

        // detach awareness listeners from open 2D/Polar/3D windows before disposal
        for (J2DEarthPanel panel : twoDWindowVec) {
            panel.setAwarenessService(null);
        }
        for (J2DPolarEarthPanel panel : twoDPolarWindowVec) {
            panel.setAwarenessService(null);
        }
        for (J3DEarthInternalPanel panel : threeDInternalWindowVec) {
            panel.dispose();
        }
        liveAwarenessFrame = null;
        openGsBrowser = null;
        openGsBrowserFrame = null;

        // close all internal windows besides the sat list
        for (JInternalFrame jif : mainDesktopPane.getAllFrames()) {
            if (!(jif.getContentPane() instanceof JObjectListPanel)) {
                jif.dispose(); // don't close sat list
            } else {
                ((JObjectListPanel) jif.getContentPane()).refreshObjectList(); // refresh the list (clear it)
                jif.setLocation(610, 5); // ini location
            }
        }

        // close all 3D views
        for (J3DEarthPanel panel : threeDWindowVec) {
            panel.closeWindow();
        }

        // clear other window Vectors in case they were not cleared correctly
        twoDWindowVec.clear();
        twoDPolarWindowVec.clear();
        satPropWindowVec.clear();
        threeDWindowVec.clear();
        threeDInternalWindowVec.clear();

        // reset save file name
        fileSaveAs = null;

        // window count reset
        twoDWindowCount = 0;
        twoDPolarWindowCount = 0;
        threeDWindowCount = 0;
        threeDInternalWindowCount = 0;

        // clear time dependant objects
        timeDependentObjects.clear();

        // reset coverage analysis
        coverageAnalyzer = null;

        System.gc(); // clean up

        return true;

    } // closeScenario

    // open file populate scenario
    public void openFile() {

        // boolean closed = closeScenario(true); // first close scenario
        //
        // if(!closed)
        // {
        // return;
        // }

        final JFileChooser fc = new JFileChooser(getFileSaveAs());
        CustomFileFilter xmlFilter = new CustomFileFilter("jst", "*.jst");
        fc.addChoosableFileFilter(xmlFilter);

        int returnVal = fc.showOpenDialog(this);

        if (returnVal == JFileChooser.APPROVE_OPTION) {
            File file = fc.getSelectedFile();

            boolean closed = closeScenario(true); // make sure it is okay to close current scenario?

            if (!closed) {
                return;
            }

            // save file name
            fileSaveAs = file.getAbsolutePath();

            // Open and load file into scenario
            try {
                // // Read from disk using FileInputStream
                // FileInputStream f_in = new FileInputStream(fileSaveAs);
                //
                // // Read object using ObjectInputStream
                // ObjectInputStream obj_in = new JSX.ObjectReader(f_in);// new
                // ObjectInputStream(f_in); // JSX
                //
                // // Read an object
                // Object obj = obj_in.readObject();
                //
                // f_in.close(); // close file

                // before version 4.0 way
                // BufferedReader in = new BufferedReader(new InputStreamReader(new
                // FileInputStream(getFileSaveAs()), "UTF8"));
                //
                // XStream xstream = new XStream();
                // Object obj = xstream.fromXML(in);

                // v4.0 - use zip file to get data out of the file
                ZipInputStream in = new ZipInputStream(new FileInputStream(getFileSaveAs()));
                ZipEntry entry = in.getNextEntry();
                XStream xstream = new XStream();
                Object obj = xstream.fromXML(in);

                if (obj instanceof JstSaveClass) // it better be
                {

                    // Cast object to a Vector
                    JstSaveClass openClass = (JstSaveClass) obj;

                    // load satHash carefully
                    satHash.clear();
                    Hashtable<String, AbstractSatellite> tempHash = openClass.getSatHash();
                    for (String key : tempHash.keySet()) {
                        satHash.put(key, tempHash.get(key)); // copy manually
                        satHash.get(key).setUse3dModel(satHash.get(key).isUse3dModel()); // auto-loads 3D models if they
                                                                                         // are used
                    }

                    // populate ground station hash
                    gsHash.clear();
                    Hashtable<String, GroundStation> tempHash2 = openClass.getGsHash();
                    for (String key : tempHash2.keySet()) {
                        gsHash.put(key, tempHash2.get(key)); // copy manually
                    }

                    // update sat List
                    objListPanel.refreshObjectList();

                    // load other data
                    this.currentJulianDate = openClass.getCurrentJulianDate();
                    this.realTimeAnimationRefreshRateMs = openClass.getRealTimeAnimationRefreshRateMs();
                    this.nonRealTimeAnimationRefreshRateMs = openClass.getNonRealTimeAnimationRefreshRateMs();
                    this.currentTimeStepSpeedIndex = openClass.getCurrentTimeStepSpeedIndex();
                    this.setLocalTimeModeSelected(openClass.isLocalTimeZoneSelected());
                    this.setRealTimeMode(openClass.isRealTimeMode());

                    this.epochTimeEqualsCurrentTime = openClass.isEpochTimeEqualsCurrentTime();
                    if (!epochTimeEqualsCurrentTime) {
                        this.scenarioEpochDate = openClass.getScenarioEpochDate();
                    }

                    // update parameters based on these new parameters
                    updateTimeStepsDataGUI();
                    setRealTimeAnimationRefreshRateMs(realTimeAnimationRefreshRateMs); // will reset all internal values
                                                                                       // correctly for refresh

                    // location of Object list
                    satListInternalFrame.setBounds(openClass.getSatListX(), openClass.getSatListY(),
                            openClass.getSatListWidth(), openClass.getSatListHeight());
                    satListInternalFrame.setSelected(true);

                    // wwj offline mode
                    this.wwjOfflineMode = openClass.isWwjOfflineMode();
                    // set ofline mode
                    try {
                        gov.nasa.worldwind.WorldWind.getNetworkStatus().setOfflineMode(wwjOfflineMode);
                    } catch (Exception ee) {
                    }

                    // coverage analyzer
                    this.coverageAnalyzer = openClass.getCa();
                    if (coverageAnalyzer != null) {
                        timeDependentObjects.add(coverageAnalyzer); // add object to time updates
                    }

                    // create all the needed 2D windows:
                    for (J2DEarthPanelSave j2dp : openClass.getTwoDWindowSaveVec()) {
                        JInternalFrame iframe = createNew2dWindow(); // create new window
                        J2DEarthPanel newPanel = twoDWindowVec.lastElement(); // get window just created

                        j2dp.copySettings2PanelAndFrame(newPanel, iframe); // copy settings to this window
                        if (gnssAwarenessService != null) {
                            newPanel.setGnssAwarenessService(gnssAwarenessService);
                        }
                        if (gnssGeometryService != null) {
                            newPanel.setGnssGeometryService(gnssGeometryService);
                        }
                        if (gnssStationService != null) {
                            newPanel.setGnssStationService(gnssStationService);
                        }
                        if (gnssIonosphereService != null) {
                            newPanel.setGnssIonosphereService(gnssIonosphereService);
                        }
                        if (gnssSbasService != null) {
                            newPanel.setGnssSbasService(gnssSbasService);
                        }
                    }

                    // create all the needed 2D Polar windows:
                    if (openClass.getTwoDPolarWindowSaveVec() != null) {
                        for (J2DPolarEarthPanelSave j2dpp : openClass.getTwoDPolarWindowSaveVec()) {
                            JInternalFrame iframe = createNew2dPolarWindow();
                            J2DPolarEarthPanel newPanel = twoDPolarWindowVec.lastElement();
                            j2dpp.copySettings2PanelAndFrame(newPanel, iframe);
                            if (gnssAwarenessService != null) {
                                newPanel.setGnssAwarenessService(gnssAwarenessService);
                            }
                            if (gnssGeometryService != null) {
                                newPanel.setGnssGeometryService(gnssGeometryService);
                            }
                            if (gnssStationService != null) {
                                newPanel.setGnssStationService(gnssStationService);
                            }
                            if (gnssIonosphereService != null) {
                                newPanel.setGnssIonosphereService(gnssIonosphereService);
                            }
                            if (gnssSbasService != null) {
                                newPanel.setGnssSbasService(gnssSbasService);
                            }
                        }
                    }

                    // create all the needed sat prop windows:
                    for (SatPropertyPanelSave propPan : openClass.getSatPropWindowSaveVec()) {
                        // addInternalFrame(JInternalFrame iframe)
                        AbstractSatellite prop = satHash.get(propPan.getName());

                        // create property Panel:
                        SatPropertyPanel newPanel = new SatPropertyPanel(prop);

                        String windowName = prop.getName().trim(); // set name - trim excess spaces

                        // create new internal frame window
                        JInternalFrame iframe = new JInternalFrame(windowName, true, true, true, true);

                        iframe.setContentPane(newPanel); // set contents pane
                        iframe.setSize(propPan.getWidth(), propPan.getHeight()); // set size

                        iframe.setVisible(true);
                        addInternalFrame(iframe, propPan.getXPos(), propPan.getYPos());
                    }

                    // PUT BEFORE 3D windows so they load correctly though data in them might be
                    // funny?
                    // update GUI -- this is messing up the 3D views.. they need some time to render
                    forceRepainting(true); // force repaint and regeneration of data

                    // create all needed 3D windows:

                    // create all 3D external windows needed
                    for (J3DEarthlPanelSave j3dp : openClass.getThreeDExtWindowSaveVec()) {
                        Container iframe = createNew3dWindow();
                        J3DEarthPanel newPanel = threeDWindowVec.lastElement(); // get window just created

                        j3dp.copySettings2PanelAndFrame(newPanel, iframe); // copy settings to this window
                        if (liveAwarenessService != null) {
                            newPanel.setAwarenessService(liveAwarenessService);
                            newPanel.refreshLaunchOverlay(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssAwarenessService != null) {
                            newPanel.setGnssAwarenessService(gnssAwarenessService);
                            newPanel.refreshGnssOverlay(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssGeometryService != null) {
                            newPanel.setGnssGeometryService(gnssGeometryService);
                            newPanel.refreshGnssDopHeatmap(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssStationService != null) {
                            newPanel.setGnssStationService(gnssStationService);
                            newPanel.refreshGnssStationsOverlay();
                        }
                        if (gnssIonosphereService != null) {
                            newPanel.setGnssIonosphereService(gnssIonosphereService);
                            newPanel.refreshIonosphereHeatmap();
                        }
                        if (gnssSbasService != null) {
                            newPanel.setGnssSbasService(gnssSbasService);
                            newPanel.refreshSbasAugmentation();
                        }
                    }
                    // create all 3D internal windows needed
                    for (J3DEarthlPanelSave j3dp : openClass.getThreeDWindowSaveVec()) {
                        JInternalFrame iframe = createNew3DInternalWindow(); // create new window
                        J3DEarthInternalPanel newPanel = threeDInternalWindowVec.lastElement(); // get window just
                                                                                                // created

                        j3dp.copySettings2PanelAndFrame(newPanel, iframe); // copy settings to this window
                        if (liveAwarenessService != null) {
                            newPanel.setAwarenessService(liveAwarenessService);
                            newPanel.refreshLaunchOverlay(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssAwarenessService != null) {
                            newPanel.setGnssAwarenessService(gnssAwarenessService);
                            newPanel.refreshGnssOverlay(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssGeometryService != null) {
                            newPanel.setGnssGeometryService(gnssGeometryService);
                            newPanel.refreshGnssDopHeatmap(currentJulianDate.getTimeInMillis());
                        }
                        if (gnssStationService != null) {
                            newPanel.setGnssStationService(gnssStationService);
                            newPanel.refreshGnssStationsOverlay();
                        }
                        if (gnssIonosphereService != null) {
                            newPanel.setGnssIonosphereService(gnssIonosphereService);
                            newPanel.refreshIonosphereHeatmap();
                        }
                        if (gnssSbasService != null) {
                            newPanel.setGnssSbasService(gnssSbasService);
                            newPanel.refreshSbasAugmentation();
                        }
                    }

                    // New 20 March 2009 -- app size and onscreen location
                    try {
                        this.setLocation(openClass.getScreenLoc());
                        this.setSize(openClass.getAppWidth(), openClass.getAppHeight());
                        this.repaint();
                    } catch (Exception e) {
                        System.out.println("Saved File didn't have any information on app size or location.");
                    }

                    // New 21 August 2009 -- saved look and feel - apply
                    try {
                        String laf = openClass.getLookFeelString();
                        if (laf != null) {
                            LafChanger.changeLaf(this, laf);
                        } else {
                            System.out.println("Saved File didn't have any look and feel data.");
                        }
                    } catch (Exception e) {
                        System.out.println("Saved File didn't have any or has invalid look and feel data.");
                    }

                    setStatusMessage("Opened file: " + file.getAbsolutePath());

                    in.close(); // c lose file
                } else {
                    JOptionPane.showMessageDialog(this,
                            "Error Opening File: Incorrect file format, may be corrupt or an old version", "OPEN ERROR",
                            JOptionPane.ERROR_MESSAGE);
                    setStatusMessage("Error Opening File: Incorrect file format");
                }
            } catch (Exception e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(this, "Error Opening File: " + e.toString(), "OPEN ERROR",
                        JOptionPane.ERROR_MESSAGE);
                setStatusMessage("Error Opening File: " + e.toString());
            }
        } // file selected

    } // openFile

    // returns if a file was selected (true) or canceled (false)
    public void saveAppAs() {
        final JFileChooser fc = new JFileChooser(getFileSaveAs());
        CustomFileFilter xmlFilter = new CustomFileFilter("jst", "*.jst");
        fc.addChoosableFileFilter(xmlFilter);

        int returnVal = fc.showSaveDialog(this);

        if (returnVal == JFileChooser.APPROVE_OPTION) {
            File file = fc.getSelectedFile();

            String extension = getExtension(file);
            if (extension != null) {
                fileSaveAs = file.getAbsolutePath();
            } else {
                // append the extension
                file = new File(file.getAbsolutePath() + ".jst");
                fileSaveAs = file.getAbsolutePath();
            }

            fileSaveAs = file.getAbsolutePath();

            // run save app:
            saveApp(getFileSaveAs());

        } // if approve

    }// saveAppAs

    public String getVersionString() {
        return versionString;
    }

    public void setVersionString(String versionString) {
        this.versionString = versionString;
    }

    public int getCurrentTimeStepSpeedIndex() {
        return currentTimeStepSpeedIndex;
    }

    public void setCurrentTimeStepSpeedIndex(int currentTimeStepSpeedIndex) {
        this.currentTimeStepSpeedIndex = currentTimeStepSpeedIndex;
    }

    public JDesktopPane getJDesktopPane() {
        return mainDesktopPane;
    }

    public Hashtable<String, AbstractSatellite> getSatHash() {
        return satHash;
    }

    public int[] getSatListWHXY() {
        return new int[] { satListInternalFrame.getWidth(), satListInternalFrame.getHeight(),
                satListInternalFrame.getX(), satListInternalFrame.getY() };
    }

    public boolean isRealTimeMode() {
        return realTimeModeCheckBox.isSelected();
    }

    public void setRealTimeMode(boolean bool) {
        if (bool == realTimeModeCheckBox.isSelected()) {
            // already the same
        } else {
            realTimeModeCheckBox.doClick();
        }
    }

    public boolean isLoalTimeModeSelected() {
        return localTimeZoneCheckBox.isSelected();
    }

    public void setLocalTimeModeSelected(boolean bool) {
        if (bool == localTimeZoneCheckBox.isSelected()) {
            // already the same
        } else {
            localTimeZoneCheckBox.doClick();
        }
    }

    // Window Listner Override methods
    public void windowActivated(WindowEvent e) {
    }

    public void windowClosed(WindowEvent e) {
    }

    public void windowDeactivated(WindowEvent e) {
    }

    public void windowDeiconified(WindowEvent e) {
    }

    public void windowIconified(WindowEvent e) {
    }

    public void windowOpened(WindowEvent e) {
    }

    public void windowClosing(WindowEvent e) {
        Object source = e.getSource();
        if (source == this) {
            shutdownLiveAwareness();
            return;
        }
        if (source instanceof JDialog dialog) {
            Container contentPane = dialog.getContentPane();
            if (contentPane instanceof J3DEarthPanel closedEarthPanel) {
                closedEarthPanel.setGnssAwarenessService(null);
                closedEarthPanel.setGnssGeometryService(null);
                closedEarthPanel.setGnssStationService(null);
                closedEarthPanel.setGnssIonosphereService(null);
                closedEarthPanel.setGnssSbasService(null);
                closedEarthPanel.dispose();
                threeDWindowVec.remove(closedEarthPanel); // remove from Vector
                System.gc(); // force garbage collection after getting rid of that window
            } else if (contentPane instanceof JConsole) {
                // enable menu item again
                commandShellMenuItem.setEnabled(true);
            }
        }
    } // windowClosing

    public double getCurrentTimeStep() {
        return timeStepSpeeds[currentTimeStepSpeedIndex];

    }

    public void setTime(long millisecs) {
        currentJulianDate.set(millisecs);

        // update maps ----------------
        // set animation direction = 0
        currentPlayDirection = 0;
        // update graphics
        updateTime();
    }

    /**
     * Set the current time of the app.
     * 
     * @param julianDate Julian Date
     */
    public void setTime(double julianDate) {
        GregorianCalendar gc = Time.convertJD2Calendar(julianDate);
        setTime(gc.getTimeInMillis());
    }

    public Time getCurrentJulianDate() {
        return currentJulianDate;
    }

    public boolean isEpochTimeEqualsCurrentTime() {
        return epochTimeEqualsCurrentTime;
    }

    public void setEpochTimeEqualsCurrentTime(boolean epochTimeEqualsCurrentTime) {
        this.epochTimeEqualsCurrentTime = epochTimeEqualsCurrentTime;
    }

    public Time getScenarioEpochDate() {
        return scenarioEpochDate;
    }

    public void setScenarioEpochDate(Time scenarioEpochDate) {
        this.scenarioEpochDate = scenarioEpochDate;
    }

    /**
     * Sets the text of the status bar and resets the timer for the message to be
     * erased
     * 
     * @param msg message to be displayed in the status bar
     */
    public void setStatusMessage(String msg) {
        statusLabel.setText(msg);
        messageTimer.restart();

        // so this shows up in console
        if (msg != null && !msg.isBlank()) {
            String prefixed = msg.startsWith("[JOreSatTrak]") ? msg : "[JOreSatTrak] " + msg;
            System.out.println(prefixed);
        }
    }

    /**
     * Starts Statusbar Animation
     */
    public void startStatusAnimation() {
        statusAnimationLabel.setIcon(busyIcons[0]);
        busyIconIndex = 0;
        busyIconTimer.start();
    }

    /**
     * Stops Statusbar Animation
     */
    public void stopStatusAnimation() {
        busyIconTimer.stop();
        statusAnimationLabel.setIcon(idleIcon);
    }

    public void setStatusProgressBarVisible(boolean visiable) {
        statusProgressBar.setVisible(visiable);
    }

    public void setStatusProgressBarText(String txt) {
        statusProgressBar.setString(txt);
    }

    public void setStatusProgressBarValue(int value) {
        statusProgressBar.setValue(value);
    }

    public Hashtable<String, GroundStation> getGsHash() {
        return gsHash;
    }

    public // running count (for naming)
    Vector<J3DEarthPanel> getThreeDWindowVec() {
        return threeDWindowVec;
    }

    public void setThreeDWindowVec(Vector<J3DEarthPanel> threeDWindowVec) {
        this.threeDWindowVec = threeDWindowVec;
    }

    public

    // WWJ online/offline mode
    boolean isWwjOfflineMode() {
        return wwjOfflineMode;
    }

    public void setWwjOfflineMode(boolean wwjOfflineMode) {
        this.wwjOfflineMode = wwjOfflineMode;
    }

    // public void setGsHash(Hashtable<String, GroundStation> gsHash)
    // {
    // this.gsHash = gsHash;
    // }

    /**
     * Display the console window
     * 
     * @param show
     */
    public void showConsoleWindow(boolean show) {
        console.setVisible(show);
    }

    public ConsoleDialog getConsole() {
        return console;
    }

    public String getFileSaveAs() {
        return fileSaveAs;
    }

    // action event for plugins run this method
    protected void runPluginAction(ActionEvent e) {
        String fileName = ((JMenuItem) e.getSource()).getText();
        // new way
        runScript("plugins/" + fileName + ".bsh");

        // // old way
        // System.out.println("Running Plugin: " + fileName);
        //
        // // runnning bash script
        // try
        // {
        // beanShellInterp.source("plugins/" + fileName + ".bsh");
        // }
        // catch(Exception ee)
        // {
        // System.out.println("Error running plugin script: " + ee.toString());
        // JOptionPane.showMessageDialog(this, "Error running plugin script: \n" +
        // ee.toString(), "Pluging Error", JOptionPane.ERROR_MESSAGE);
        // }
    } // runPluginAction

    /**
     *
     * @param scriptFilePath full or relative path to the script file to be executed
     */
    public void runScript(String scriptFilePath) {
        System.out.println("Running Plugin: " + scriptFilePath);

        // runnning bash script
        try {
            beanShellInterp.source(scriptFilePath);
        } catch (Exception ee) {
            System.out.println("Error running plugin script (" + scriptFilePath + "): " + ee.toString());
            JOptionPane.showMessageDialog(this,
                    "Error running plugin script (" + scriptFilePath + "): \n" + ee.toString(), "Pluging Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    } // runScript

    // // moved to 3D views
    // public double getFarClippingPlaneDist()
    // {
    // return farClippingPlaneDist;
    // }
    //
    // public void setFarClippingPlaneDist(double farClippingPlaneDist)
    // {
    // this.farClippingPlaneDist = farClippingPlaneDist;
    // // now set all 3d windows:
    // for(J3DEarthInternalPanel panel : threeDInternalWindowVec)
    // {
    // panel.setFarClipDistance(farClippingPlaneDist);
    // }
    // for(J3DEarthPanel panel : threeDWindowVec)
    // {
    // panel.setFarClipDistance(farClippingPlaneDist);
    // }
    // }

    // moved to the indivulde 3d views
    // public double getNearClippingPlaneDist()
    // {
    // return nearClippingPlaneDist;
    // }
    //
    // public void setNearClippingPlaneDist(double nearClippingPlaneDist)
    // {
    // this.nearClippingPlaneDist = nearClippingPlaneDist;
    // // now set all 3d windows:
    // for(J3DEarthInternalPanel panel : threeDInternalWindowVec)
    // {
    // panel.setNearClipDistance(nearClippingPlaneDist);
    // }
    // for(J3DEarthPanel panel : threeDWindowVec)
    // {
    // panel.setNearClipDistance(nearClippingPlaneDist);
    // }
    // }

    public CoverageAnalyzer getCoverageAnalyzer() {
        return coverageAnalyzer;
    }

    public void addCustomSat() {
        // start status bar animation
        startStatusAnimation();

        // get a name from the user:
        String name = JOptionPane.showInputDialog(this, "Custom Satellite Name");

        stopStatusAnimation();

        // call overloaded function with name
        addCustomSat(name);
    }

    public void addCustomSat(String name) {
        // add new custom sat to the list
        // is not already in list
        // add to hashTable

        // if nothing given:
        if (name == null || name.equalsIgnoreCase("")) {
            // System.out.println("returned");
            this.setStatusMessage("Custom Satellite Canceled: Either by user or not supplying a name.");
            return;
        }

        CustomSatellite prop = new CustomSatellite(name, this.getScenarioEpochDate());

        satHash.put(name, prop);

        // set satellite time to current date
        prop.propogate2JulDate(this.getCurrentJulTime());

        // add item to the Object list tree
        objListPanel.addSat2List(prop);

        // //topSatTreeNode.add( new IconTreeNode(name) );
        // IconTreeNode newNode = new IconTreeNode(name);
        // // assign icon to node
        // newNode.setIcon(new
        // ImageIcon(Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/custom/sat_icon_cst.png"))));
        //
        // treeModel.insertNodeInto(newNode, topSatTreeNode,
        // topSatTreeNode.getChildCount());
        //
        //
        // //System.out.println("node added: " + name);
        // objectTree.scrollPathToVisible(getPath(newNode));

        this.setStatusMessage("Custom Satellite Added: " + name);
        // open properties panel
        objListPanel.openCurrentOptions(prop);
    }

    public // 3D windows
    Vector<J3DEarthInternalPanel> getThreeDInternalWindowVec() {
        return threeDInternalWindowVec;
    }

    public // -1 value Means auto adjusting
    // WorldWindGLCanvas so all 3D windows can share resources like 3D models
    WorldWindowGLCanvas getWwd() {
        // if current wwd is null - create one!
        if (wwd == null) {
            wwd = new WorldWindowGLCanvas(); // make first one
        }

        return wwd;
    } // get wwd

    public double getFpsAnimation() {
        return fpsAnimation;
    }

    public Vector<J2DEarthPanel> getTwoDWindowVec() {
        return twoDWindowVec;

    }

    public Vector<J2DPolarEarthPanel> getTwoDPolarWindowVec() {
        return twoDPolarWindowVec;
    }

    public J2DEarthPanel getNonDisplayed2DEarthPanel(int height) {
        int width = 2 * height;
        // create panel
        J2DEarthPanel earthPanel = new J2DEarthPanel(satHash, gsHash, zoomIntoggleButton, zoomOuttoggleButton,
                recenterToggleButton, currentJulianDate, sun, this);
        // insure that the panel is the correct size and all background painting has
        // been done
        earthPanel.getImageMap().setSize(width, height);
        earthPanel.setSize(width, height);
        earthPanel.rescaleAndSetBackgroundImage();
        // return
        return earthPanel;

    }

    /**
     * Configures the default Orekit data context.
     * Looks for orekit-data-main.zip, orekit-data.zip, or the unzipped folder in
     * the data/ directory.
     */
    public static void initOrekitData() {
        File orekitDataZip = new File("data/orekit-data-main.zip");
        if (!orekitDataZip.exists()) {
            orekitDataZip = new File("data/orekit-data.zip");
        }

        File orekitDataDir = new File("data/orekit-data-main");
        if (!orekitDataDir.exists()) {
            orekitDataDir = new File("data/orekit-data");
        }

        DataProvidersManager manager = DataContext.getDefault().getDataProvidersManager();

        if (orekitDataZip.exists()) {
            manager.addProvider(new ZipJarCrawler(orekitDataZip));
            System.out.println("[JOreSatTrak] Orekit data loaded from archive: " + orekitDataZip.getAbsolutePath());
        } else if (orekitDataDir.exists() && orekitDataDir.isDirectory()) {
            manager.addProvider(new DirectoryCrawler(orekitDataDir));
            System.out.println("[JOreSatTrak] Orekit data loaded from directory: " + orekitDataDir.getAbsolutePath());
        } else {
            System.err.println("[JOreSatTrak] WARNING: No Orekit data repository found in 'data/' folder!");
        }
    }

    /**
     * @param args the command line arguments
     *
     *             if run with no command line parameters the GUI is displayed
     *             if run with a command line argument with the path of a script it
     *             will be executed
     *             example : java JSatTrak runme.bsh > satLog.txt (will run the
     *             script runme.bsh and save output to the satLog.txt file)
     */
    public static void main(final String args[]) {
        jsattrak.utilities.Console.install();
        final SplashAnimator splashAnimator = (args.length == 0) ? SplashAnimator.start() : null;

        try {
            System.out.println("[JOreSatTrak] Starting Orekit initialization...");
            initOrekitData();
        } catch (Exception e) {
            System.err.println("[JOreSatTrak] Error initializing Orekit data: " + e.getMessage());
            e.printStackTrace();
        }
        // no command line arguments
        if (args.length == 0) {
            java.awt.EventQueue.invokeLater(new Runnable() {
                public void run() {
                    try {
                        System.out.println("[JOreSatTrak] Starting JSatTrak initialization...");
                        JSatTrak app = new JSatTrak();
                        System.out.println("[JOreSatTrak] Setting frame visible...");
                        app.setVisible(true);
                        if (splashAnimator != null) {
                            splashAnimator.stop();
                        }
                        System.out.println("[JOreSatTrak] Application window shown.");
                    } catch (Throwable t) {
                        if (splashAnimator != null) {
                            splashAnimator.stop();
                        }
                        System.err.println("[JOreSatTrak] Uncaught exception during startup:");
                        t.printStackTrace();
                    }
                } // run
            });
        } else // no GUI
        {
            // see if command line is a exisiting file (assume it is a .bsh file and try to
            // run it)
            File inScriptFile = new File(args[0]);
            if (inScriptFile.exists()) {
                long t1 = System.currentTimeMillis();
                JSatTrak app = new JSatTrak();
                // runnning bash script
                try {
                    app.beanShellInterp.source(args[0]);
                } catch (Exception ee) {
                    System.err.println("[JOreSatTrak] Error running script: " + ee.toString());
                }

                // close JSatTrakApp
                app.dispose();

                long dt = System.currentTimeMillis() - t1;
                System.err.println("[JOreSatTrak] Time to Execute (sec): " + dt / 1000.0);

            } // file exsists
            else {
                System.err.println("[JOreSatTrak] File does not exist: " + inScriptFile.getAbsolutePath());
            }

            System.exit(0); // exit

        } // program ran with line args

    } // main

    /**
     * @return the sun
     */
    public Sun getSun() {
        return sun;
    }

    private void setLookandFeel(JDialog iframe) {
        // set icon
        iframe.setIconImage(
                Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));
        ////// SEG 23 March 2009 ///////////////////////////////
        // Check look and feel to see if this JDialog should have a deocrated window
        boolean canBeDecoratedByLAF = UIManager.getLookAndFeel().getSupportsWindowDecorations();
        if (canBeDecoratedByLAF != iframe.isUndecorated()) {
            // boolean wasVisible = iframe.isVisible();
            // iframe.setVisible(false);
            iframe.dispose();
            if (!canBeDecoratedByLAF) // || wasOriginallyDecoratedByOS
            {
                // see the java docs under the method
                // JFrame.setDefaultLookAndFeelDecorated(boolean
                // value) for description of these 2 lines:
                iframe.setUndecorated(false);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.NONE);

            } else {
                iframe.setUndecorated(true);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.FRAME);
            }
        }
        ///////////////////////////////// window decoration check
    } // setLookandFeel

    @Override
    public void dispose() {
        shutdownLiveAwareness();
        super.dispose();
    }

    private void registerLiveAwarenessLifecycle() {
        this.addWindowListener(this);
        this.liveAwarenessShutdownHook = new Thread(this::shutdownLiveAwareness, "LiveAwareness-shutdown");
        Runtime.getRuntime().addShutdownHook(this.liveAwarenessShutdownHook);
        this.liveAwarenessListener = new AwarenessStateListener() {
            @Override
            public void onAwarenessDataChanged() {
                forceRepainting();
                refreshOpenGsBrowserIfCompanionPadsChanged();
            }

            @Override
            public void onSelectionChanged(String selectedLaunchId) {
                forceRepainting();
            }

            @Override
            public void onStatusMessage(String message, boolean isWarning) {
                if (message != null && !message.isBlank()) {
                    setStatusMessage(message);
                }
            }

            @Override
            public void onOpenUiRequested() {
                openOrFocusLiveAwareness();
            }
        };
        liveAwarenessService.addListener(liveAwarenessListener);
        liveAwarenessService.initializeAtStartup();

        if (gnssAwarenessService != null) {
            this.gnssAwarenessListener = new GnssStateListener() {
                @Override
                public void onGnssDataChanged() {
                    forceRepainting();
                }

                @Override
                public void onGnssSelectionChanged(String selectedPrnId) {
                    forceRepainting();
                }

                @Override
                public void onGnssStatusMessage(String message, boolean isWarning) {
                    if (message != null && !message.isBlank()) {
                        setStatusMessage(message);
                    }
                }

                @Override
                public void onOpenGnssUiRequested() {
                    openOrFocusLiveAwareness(GnssAwarenessService.FEED_ID);
                }
            };
            gnssAwarenessService.addListener(gnssAwarenessListener);
            gnssAwarenessService.initializeAtStartup();
        }
        if (gnssGeometryService != null) {
            this.gnssGeometryListener = new GnssGeometryListener() {
                @Override
                public void onGeometryDataChanged() {
                    forceRepainting();
                }

                @Override
                public void onObserverChanged(GnssObserverPosition observer) {
                    if (observer != null) {
                        setStatusMessage(String.format(java.util.Locale.US,
                                "GNSS observer set to %s (%.3f\u00b0, %.3f\u00b0)",
                                observer.label(), observer.latDeg(), observer.lonDeg()));
                    }
                    forceRepainting();
                }

                @Override
                public void onPickOnMapModeChanged(boolean pickMode) {
                    setStatusMessage(pickMode
                            ? "Click any 2D, Polar, or 3D map to set GNSS observer..."
                            : "Ready");
                    forceRepainting();
                }

                @Override
                public void onHeatmapUpdated(GnssDopGrid grid) {
                    forceRepainting();
                }

                @Override
                public void onGeometryStatusMessage(String message, boolean isError) {
                    if (message != null && !message.isBlank()) {
                        setStatusMessage(message);
                    }
                }
            };
            gnssGeometryService.addListener(gnssGeometryListener);
        }
        if (gnssStationService != null) {
            this.gnssStationListener = new GnssStationListener() {
                @Override
                public void onStationCatalogChanged() {
                    forceRepainting();
                }

                @Override
                public void onSelectedStationChanged(String selectedStationId) {
                    if (selectedStationId != null && !selectedStationId.isBlank()) {
                        setStatusMessage("GNSS Station selected: " + selectedStationId);
                    }
                    forceRepainting();
                }

                @Override
                public void onRegionalScanUpdated(RegionalScanReport report) {
                    forceRepainting();
                }

                @Override
                public void onStationStatusMessage(String message, boolean isWarning) {
                    if (message != null && !message.isBlank()) {
                        setStatusMessage(message);
                    }
                }

                @Override
                public void onMapOverlayStateChanged(boolean enabled) {
                    forceRepainting();
                }
            };
            gnssStationService.addListener(gnssStationListener);
            gnssStationService.initializeAtStartup();
        }
        if (gnssIonosphereService != null) {
            this.gnssIonosphereListener = new IonosphereListener() {
                @Override
                public void onIonosphereDataChanged() {
                    forceRepainting();
                }

                @Override
                public void onMapOverlayStateChanged(boolean enabled) {
                    forceRepainting();
                }

                @Override
                public void onIonosphereStatusMessage(String message, boolean isWarning) {
                    if (message != null && !message.isBlank()) {
                        setStatusMessage(message);
                    }
                }
            };
            gnssIonosphereService.addListener(gnssIonosphereListener);
            gnssIonosphereService.initializeAtStartup();
        }
        if (gnssSbasService != null) {
            this.gnssSbasListener = new SbasListener() {
                @Override
                public void onSbasDataChanged() {
                    forceRepainting();
                }

                @Override
                public void onMapOverlayStateChanged(boolean enabled) {
                    forceRepainting();
                }

                @Override
                public void onSbasStatusMessage(String message, boolean isWarning) {
                    if (message != null && !message.isBlank()) {
                        setStatusMessage(message);
                    }
                }
            };
            gnssSbasService.addListener(gnssSbasListener);
            gnssSbasService.initializeAtStartup();
        }
    }

    private void shutdownLiveAwareness() {
        if (!liveAwarenessShutdown.compareAndSet(false, true)) {
            return;
        }
        if (liveAwarenessShutdownHook != null && Thread.currentThread() != liveAwarenessShutdownHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(liveAwarenessShutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM shutdown already in progress
            }
            liveAwarenessShutdownHook = null;
        }
        if (liveAwarenessService != null && liveAwarenessListener != null) {
            liveAwarenessService.removeListener(liveAwarenessListener);
        }
        if (gnssAwarenessService != null && gnssAwarenessListener != null) {
            gnssAwarenessService.removeListener(gnssAwarenessListener);
        }
        if (gnssGeometryService != null && gnssGeometryListener != null) {
            gnssGeometryService.removeListener(gnssGeometryListener);
        }
        if (gnssStationService != null && gnssStationListener != null) {
            gnssStationService.removeListener(gnssStationListener);
        }
        if (gnssIonosphereService != null && gnssIonosphereListener != null) {
            gnssIonosphereService.removeListener(gnssIonosphereListener);
        }
        if (gnssSbasService != null && gnssSbasListener != null) {
            gnssSbasService.removeListener(gnssSbasListener);
        }
        if (SwingUtilities.isEventDispatchThread()) {
            for (J2DEarthPanel panel : twoDWindowVec) {
                panel.setAwarenessService(null);
                panel.setGnssAwarenessService(null);
                panel.setGnssGeometryService(null);
                panel.setGnssStationService(null);
                panel.setGnssIonosphereService(null);
                panel.setGnssSbasService(null);
            }
            for (J2DPolarEarthPanel panel : twoDPolarWindowVec) {
                panel.setAwarenessService(null);
                panel.setGnssAwarenessService(null);
                panel.setGnssGeometryService(null);
                panel.setGnssStationService(null);
                panel.setGnssIonosphereService(null);
                panel.setGnssSbasService(null);
            }
            for (J3DEarthPanel panel : threeDWindowVec) {
                panel.setGnssAwarenessService(null);
                panel.setGnssGeometryService(null);
                panel.setGnssStationService(null);
                panel.setGnssIonosphereService(null);
                panel.setGnssSbasService(null);
                panel.dispose();
            }
            for (J3DEarthInternalPanel panel : threeDInternalWindowVec) {
                panel.setGnssAwarenessService(null);
                panel.setGnssGeometryService(null);
                panel.setGnssStationService(null);
                panel.setGnssIonosphereService(null);
                panel.setGnssSbasService(null);
                panel.dispose();
            }
            if (liveAwarenessFrame != null) {
                liveAwarenessFrame.dispose();
                liveAwarenessFrame = null;
            }
        }
        if (liveAwarenessService != null) {
            liveAwarenessService.shutdown();
        }
        if (gnssSbasService != null) {
            gnssSbasService.shutdown();
        }
        if (gnssIonosphereService != null) {
            gnssIonosphereService.shutdown();
        }
        if (gnssStationService != null) {
            gnssStationService.shutdown();
        }
        if (gnssGeometryService != null) {
            gnssGeometryService.shutdown();
        }
        if (gnssAwarenessService != null) {
            gnssAwarenessService.shutdown();
        }
    }

    private List<GroundStationCatalogRepository.CatalogEntry> loadLaunchApiPadsQuietly() {
        return loadLaunchApiPads(groundStationCatalogRepository);
    }

    private void refreshOpenGsBrowserIfCompanionPadsChanged() {
        this.lastLaunchPadEntries = syncLaunchApiPadSnapshot(
                groundStationCatalogRepository,
                this.lastLaunchPadEntries,
                () -> {
                    if (openGsBrowser != null) {
                        openGsBrowser.reloadCatalog();
                    }
                });
    }

    public static List<GroundStationCatalogRepository.CatalogEntry> loadLaunchApiPads(
            GroundStationCatalogRepository repo) {
        if (repo == null) {
            return List.of();
        }
        try {
            List<GroundStationCatalogRepository.CatalogEntry> pads = repo
                    .loadGroupedCatalog()
                    .get(GroundStationCatalogRepository.LAUNCH_API_NETWORK);
            return pads != null ? List.copyOf(pads) : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public static List<GroundStationCatalogRepository.CatalogEntry> syncLaunchApiPadSnapshot(
            GroundStationCatalogRepository repo,
            List<GroundStationCatalogRepository.CatalogEntry> previousPads,
            Runnable onCompanionPadsChanged) {
        List<GroundStationCatalogRepository.CatalogEntry> currentPads = loadLaunchApiPads(repo);
        if (!Objects.equals(previousPads, currentPads)) {
            if (onCompanionPadsChanged != null) {
                onCompanionPadsChanged.run();
            }
            return currentPads;
        }
        return previousPads != null ? previousPads : List.of();
    }

    private TimeZone getActiveDisplayTimeZone() {
        return resolveDisplayTimeZone(isLoalTimeModeSelected(), localTZ);
    }

    private void refreshLiveAwarenessFrameDisplay() {
        if (liveAwarenessFrame != null && liveAwarenessFrame.isVisible()) {
            liveAwarenessFrame.refreshDisplay(
                    currentJulianDate.getTimeInMillis(),
                    isRealTimeMode(),
                    getActiveDisplayTimeZone());
        }
    }

    public LiveAwarenessService getLiveAwarenessService() {
        return liveAwarenessService;
    }

    public GnssAwarenessService getGnssAwarenessService() {
        return gnssAwarenessService;
    }

    public void openOrFocusLiveAwareness() {
        openOrFocusLiveAwareness(null);
    }

    public GnssGeometryService getGnssGeometryService() {
        return gnssGeometryService;
    }

    public GnssStationService getGnssStationService() {
        return gnssStationService;
    }

    public GnssIonosphereService getGnssIonosphereService() {
        return gnssIonosphereService;
    }

    public GnssSbasService getGnssSbasService() {
        return gnssSbasService;
    }

    public void openOrFocusLiveAwareness(String preferredFeedId) {
        if (liveAwarenessService == null) {
            return;
        }
        liveAwarenessService.ensureActivated();
        if (gnssAwarenessService != null && gnssAwarenessService.isFeedEnabled()) {
            gnssAwarenessService.ensureActivated();
        }

        if (liveAwarenessFrame == null || liveAwarenessFrame.isClosed()) {
            liveAwarenessFrame = new LiveAwarenessInternalFrame(
                    liveAwarenessService,
                    gnssAwarenessService,
                    gnssGeometryService,
                    gnssStationService,
                    gnssIonosphereService,
                    gnssSbasService,
                    () -> gsHash.values(),
                    this::jumpToEpochMillis,
                    this::centerAllMapsOn,
                    this::openPayloadTleImportDialog,
                    this::showSatBrowserInternalFrame,
                    this::openLiveDataSourcesDialog,
                    sat -> {
                        if (promoteGnssSatelliteToObjectList(sat)) {
                            refreshLiveAwarenessFrameDisplay();
                        }
                    },
                    sat -> isGnssSatelliteInObjectList(satHash, sat));
            liveAwarenessFrame.addInternalFrameListener(this);
            liveAwarenessFrame.setLocation(30, 30);
            mainDesktopPane.add(liveAwarenessFrame);
        } else if (liveAwarenessFrame.getParent() == null) {
            mainDesktopPane.add(liveAwarenessFrame);
        }

        liveAwarenessFrame.refreshDisplay(
                currentJulianDate.getTimeInMillis(),
                isRealTimeMode(),
                getActiveDisplayTimeZone());

        if (preferredFeedId != null && !preferredFeedId.isBlank()) {
            liveAwarenessFrame.selectFeedTab(preferredFeedId);
        }

        if (!liveAwarenessFrame.isVisible()) {
            liveAwarenessFrame.setVisible(true);
        }
        try {
            if (liveAwarenessFrame.isIcon()) {
                liveAwarenessFrame.setIcon(false);
            }
            liveAwarenessFrame.moveToFront();
            liveAwarenessFrame.setSelected(true);
        } catch (PropertyVetoException ignored) {
        }
    }

    public void openLiveDataSourcesDialog() {
        if (liveAwarenessService == null) {
            return;
        }
        LiveDataSourcesDialog dialog = new LiveDataSourcesDialog(this, liveAwarenessService, gnssAwarenessService);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        if (dialog.isSaved()) {
            handleLiveDataSourcesSaved(liveAwarenessService, gnssIonosphereService, gnssSbasService);
        }
    }

    public static void handleLiveDataSourcesSaved(
            LiveAwarenessService liveSvc, GnssIonosphereService ionoSvc) {
        handleLiveDataSourcesSaved(liveSvc, ionoSvc, null);
    }

    public static void handleLiveDataSourcesSaved(
            LiveAwarenessService liveSvc,
            GnssIonosphereService ionoSvc,
            GnssSbasService sbasSvc) {
        AwarenessSettings saved = liveSvc != null ? liveSvc.getSettings() : null;
        if (ionoSvc != null) {
            if (saved != null && saved.isGnssFeedEnabled()) {
                ionoSvc.activate(false);
            }
            ionoSvc.refreshNowAsync();
        }
        if (sbasSvc != null) {
            if (saved != null) {
                sbasSvc.applySettingsSnapshotWithoutSaving(saved);
                if (saved.isGnssFeedEnabled()) {
                    sbasSvc.activate(false);
                }
            }
            sbasSvc.refreshNowAsync();
        }
    }

    public void showGnssHelpDialog() {
        javax.swing.JEditorPane htmlPane = new javax.swing.JEditorPane("text/html", buildGnssHelpHtml());
        htmlPane.setEditable(false);
        htmlPane.setCaretPosition(0);
        javax.swing.JScrollPane scroll = new javax.swing.JScrollPane(htmlPane);
        scroll.setPreferredSize(new Dimension(620, 440));
        JOptionPane.showMessageDialog(this, scroll, "GNSS Constellation Status Help", JOptionPane.INFORMATION_MESSAGE);
    }

    public static String buildGnssHelpHtml() {
        return """
                <html><body style='font-family:sans-serif;padding:8px;'>
                <h2>GNSS Constellation Status &amp; Satellite Availability</h2>
                <p>Displays live constellation health for <b>GPS</b> (\u25CF), <b>Galileo</b> (\u25C6),
                <b>GLONASS</b> (\u25B2), and <b>BeiDou</b> (\u25A0) on 2D Equirectangular, 2D Polar, and 3D globes.</p>
                <h3>Public Data Sources</h3>
                <ul>
                  <li><b>IGS SINEX</b>: Satellite catalogue identity (PRN, SVN, NORAD, COSPAR, plane/slot, epoch history).</li>
                  <li><b>GNSS TLEs</b> (CelesTrak / Space-Track / bundled fallback): Mean orbital elements propagated via Orekit SGP4.</li>
                  <li><b>BKG BRDC RINEX</b>: Mixed RINEX 3/4 navigation broadcast health bits (15-min refresh).</li>
                  <li><b>USCG NAVCEN</b>: GPS operational status table &amp; NANU outage notices.</li>
                  <li><b>EU GSC</b>: Galileo constellation status &amp; NAGU notices (with automatic notice-unavailable notice when portal XML/JSON cannot be read).</li>
                  <li><b>Manual Overrides</b>: Local user-editable list (<code>~/.joresattrak/gnss-manual-status.json</code>) for GLONASS/BeiDou testing overrides.</li>
                </ul>
                <h3>Status Colours</h3>
                <ul>
                  <li><b>Operational</b> (Green): Satellite is broadcasting healthy signals with no blocking outage or testing status.</li>
                  <li><b>Testing</b> (Amber): Commissioning, flight test, or manual override testing.</li>
                  <li><b>Unavailable</b> (Red): Active outage notice (NANU/NAGU), operator unusable, unhealthy broadcast flag, or &gt;4h absent from BRDC.</li>
                  <li><b>No status data</b> (Grey): Insufficient status evidence loaded.</li>
                </ul>
                <h3>Scenario Integration</h3>
                <p>Select any satellite in the GNSS table or on a map and click <b>Add to Object List</b> to promote its matched TLE
                as an ordinary tracked <code>SatelliteTleSGP4</code> object for ground tracks, access, and coverage analysis.</p>
                <h3>Layer 2: Satellite Geometry &amp; Positioning Quality (DOP)</h3>
                <ul>
                  <li><b>Metrics</b>: Computes instantaneous <b>GDOP</b>, <b>PDOP</b>, <b>HDOP</b>, <b>VDOP</b>, and <b>TDOP</b>
                  from ECEF/ENU line-of-sight geometry at the selected observer coordinates and <b>Elevation Mask</b> (0\u00b0\u201345\u00b0).</li>
                  <li><b>Ephemeris Priority</b>: Uses local <b>SP3</b> (or local <b>RINEX Nav</b>) when loaded, otherwise live/cached
                  multi-GNSS <b>BRDC</b> ephemerides, falling back to <b>TLE</b> outside broadcast validity windows; badges clearly show
                  provenance and warn when SP3 is evaluated without live health flags.</li>
                  <li><b>Polar Skyplot &amp; 24h Profile</b>: Plots azimuth/elevation tracks, exclusion reasons, and a 24h DOP timeline
                  (click any sample to jump the Sim Clock).</li>
                  <li><b>Global DOP Heatmap</b>: Toggleable global grid overlay across 2D, Polar, and 3D views (5\u00b0 / 2.5\u00b0 resolution).</li>
                </ul>
                <h3>Layer 3: Ground Reference Stations &amp; Real GNSS Measurements</h3>
                <ul>
                  <li><b>Reference Networks</b>: Aggregates <b>IGS</b>, <b>EUREF Permanent Network (EPN)</b>, and <b>NOAA CORS</b> permanent geodetic receivers (plus local RINEX 2/3/4 and Hatanaka CRX files) with hardware, antenna, constellation, latency, and availability metadata.</li>
                  <li><b>Map Overlay</b>: Toggle <b>Show Stations on maps</b> inside the <b>GNSS Stations</b> tab to render clustered beacon pins (#3FBF6A online, #FA8C16 delayed, #E5484D offline/alert) and active regional RF interference rings across 2D, Polar, and 3D maps.</li>
                  <li><b>Measurement Inspector</b>: Compares predicted vs. actually tracked satellites in a C/N0-colored Polar Skyplot, charts C/N0 distribution &amp; elevation-normalized <b>&Delta;C/N0</b>, detects LLI + geometry-free cycle slips, computes <b>MP1 / MP2</b> multipath RMS, and runs local weighted Gauss-Newton <b>SPP verification</b> against surveyed monument coordinates when matching BRDC/SP3 clocks are loaded.</li>
                  <li><b>Regional Interference Scan</b>: Evaluates nearby stations around a selected center site to surface synchronized high-elevation C/N0 drops, missing satellites, and potential RF interference across shared constellations.</li>
                </ul>
                <h3>Layer 4: Ionosphere &amp; Space Weather Conditions</h3>
                <ul>
                  <li><b>TEC &amp; Single-Frequency Delay Maps</b>: Renders global Vertical TEC (<b>TECU</b>), band-scaled thin-shell single-frequency ionospheric delay (L1/E1, L2, L5/E5a, B1C/B2a in meters), and VTEC RMS uncertainty across 2D Equirectangular, 2D Polar, and 3D globes using zero-login live <b>NOAA SWPC GloTEC</b> and <b>CODE / BKG IONEX</b> feeds (including satellite <b>DCBs</b>).</li>
                  <li><b>TEC Anomaly &amp; Disturbance Maps</b>: Displays real-time ionospheric storm enhancements and depletions (&Delta;TEC) against GloTEC's <b>30-day median</b> baseline or IONEX <b>diurnal zonal median</b> baseline, paired with live <b>NOAA SWPC</b> <b>Kp</b> (G-scale), <b>Dst</b>, and <b>F10.7</b> space-weather indices.</li>
                  <li><b>ROTI Scintillation (Polar &amp; Station)</b>: Projects <b>IGS Polar ROTI</b> maps (MLAT/MLT &rarr; geographic) onto 2D/Polar/3D views and computes unclipped dual-frequency carrier-phase <b>ROTI</b> (TECU/min, 5-min sliding windows with Melbourne-W&uuml;bbena + LLI cycle-slip arc splitting) from Layer 3 or local RINEX 2/3/4 files.</li>
                  <li><b>NASA CDDIS Earthdata Token Setup (Optional)</b>: Open <b>Sources</b> &rarr; <b>Ionosphere IONEX / ROTI</b>, enable <i>NASA CDDIS IONEX &amp; IGS ROTI (Earthdata)</i>, select <code>BEARER_TOKEN</code>, and paste your Earthdata token; Bearer tokens are strictly scoped to NASA/Earthdata hosts across redirects.</li>
                  <li><b>Offline Training Scenarios</b>: Select <b>Training: Quiet Solar Day</b> or <b>Training: G4 Geomagnetic Storm</b> in the <b>Ionosphere</b> tab to explore realistic storm TEC, disturbance, space weather, DCB, and ROTI scenarios completely offline without leaking live data.</li>
                  <li><b>Source &amp; Provenance Transparency</b>: Live, Cached, Local, and Training provenance badges appear continuously in the Ionosphere hub header, Active Sources strip, and 2D/Polar/3D map legends (<code>Offline</code>, <code>Cached</code>, <code>LIVE</code>, or <code>TRAINING</code>).</li>
                </ul>
                <h3>Layer 5: SBAS Augmentation &amp; Integrity (EGNOS, WAAS, MSAS, GAGAN, SDCM)</h3>
                <ul>
                  <li><b>Global 5-System SBAS Coverage</b>: Tracks GEO augmentation satellites, RIMS/WRS reference networks, coverage contours, and live CelesTrak SBAS TLEs plus operator <b>Service Notices</b> and status feeds for <b>EGNOS</b>, <b>WAAS</b>, <b>MSAS</b>, <b>GAGAN</b>, and <b>SDCM</b>.</li>
                  <li><b>RTCA DO-229 Protection Levels &amp; Alert Limits</b>: Evaluates fault-free <code>HPL</code> / <code>VPL</code> against aviation alert limits (<code>HAL</code> / <code>VAL</code> for <b>NPA</b>, <b>APV-I</b>, <b>LPV</b>, <b>LPV-200</b>, and <b>CAT-I</b>), strictly excluding <code>MT 0</code> test GEOs and <code>UDREI &ge; 14</code> satellites, and coupling Layer 4 geomagnetic storms into Nominal SDD <code>GIVEI</code> inflation.</li>
                  <li><b>EMS &amp; NMEA Import</b>: Import CRC-24Q-verified RTCA DO-229 <b>EMS</b> correction archives (MT 0&ndash;27 fast, long-term, and IGP grids) or receiver <b>NMEA</b> integrity logs (<code>GGA</code>, <code>GSA</code>, <code>GST</code>, <code>GBS</code>) for receiver-reported protection bounds.</li>
                  <li><b>Training Scenarios &amp; Map Overlays</b>: Run offline <b>Training Scenarios</b> (<i>EGNOS Nominal Europe</i>, <i>EGNOS Storm / Degraded</i>, <i>WAAS Nominal North America</i>) and toggle SBAS availability grids, footprints, RIMS/WRS pins, IGP grids, and GEO nadir rays across 2D, Polar, and 3D views with continuous provenance badges.</li>
                </ul>
                </body></html>
                """;
    }

    public boolean promoteGnssSatelliteToObjectList(GnssSatelliteState state) {
        if (state == null || state.tle() == null) {
            return false;
        }
        boolean added = addOrUpdateSatelliteFromTle(state.tle(), false);
        if (added && state.catalog() != null) {
            setStatusMessage("Added GNSS satellite " + state.catalog().prnId() + " to Object List");
        }
        return added;
    }

    public static boolean isGnssSatelliteInObjectList(
            Map<String, AbstractSatellite> satHash, GnssSatelliteState state) {
        if (satHash == null || satHash.isEmpty() || state == null || state.catalog() == null) {
            return false;
        }
        Set<String> existingNames = new HashSet<>();
        Set<Integer> existingNoradIds = new HashSet<>();
        collectExistingSatelliteIdentifiers(satHash, existingNames, existingNoradIds);

        int catalogNorad = state.catalog().noradId();
        int tleNorad = state.tle() != null ? PayloadTleMatcher.extractNoradId(state.tle()) : -1;
        if ((catalogNorad > 0 && existingNoradIds.contains(catalogNorad))
                || (tleNorad > 0 && existingNoradIds.contains(tleNorad))) {
            return true;
        }

        String prnId = state.catalog().prnId();
        String tleName = state.tle() != null ? state.tle().getSatName() : null;
        for (String existing : existingNames) {
            if (existing == null || existing.isBlank()) {
                continue;
            }
            String trimmed = existing.trim();
            if ((prnId != null && trimmed.equalsIgnoreCase(prnId.trim()))
                    || (tleName != null && trimmed.equalsIgnoreCase(tleName.trim()))) {
                return true;
            }
        }
        return false;
    }

    public void jumpToEpochMillis(long epochMillis) {
        applyJumpToEpochMillis(
                currentJulianDate,
                epochMillis,
                isRealTimeMode(),
                () -> setRealTimeMode(false),
                this::checkTimeDiffResetGroundTracks,
                () -> {
                    currentPlayDirection = 0;
                    stopAnimation();
                },
                () -> {
                    updateTime();
                    long simMillis = currentJulianDate.getTimeInMillis();
                    for (J3DEarthPanel panel : threeDWindowVec) {
                        panel.refreshLaunchOverlay(simMillis);
                        panel.refreshGnssOverlay(simMillis);
                        panel.refreshGnssDopHeatmap(simMillis);
                        panel.refreshIonosphereHeatmap();
                        panel.refreshSbasAugmentation();
                    }
                    for (J3DEarthInternalPanel panel : threeDInternalWindowVec) {
                        panel.refreshLaunchOverlay(simMillis);
                        panel.refreshGnssOverlay(simMillis);
                        panel.refreshGnssDopHeatmap(simMillis);
                        panel.refreshIonosphereHeatmap();
                        panel.refreshSbasAugmentation();
                    }
                });
    }

    public void centerAllMapsOn(double latDeg, double lonDeg) {
        centerMapsOn(twoDWindowVec, twoDPolarWindowVec, threeDWindowVec, threeDInternalWindowVec, latDeg, lonDeg);
    }

    public boolean addOrUpdateSatelliteFromTle(TLE tle, boolean updateIfPresent) {
        return addOrUpdateSatelliteFromTleInternal(tle, updateIfPresent, true);
    }

    private boolean addOrUpdateSatelliteFromTleInternal(TLE tle, boolean updateIfPresent, boolean refreshUi) {
        return addOrUpdateSatelliteFromTle(
                satHash,
                tle,
                updateIfPresent,
                currentJulianDate.getJulianDate(),
                prop -> objListPanel.addSat2List(prop),
                refreshUi ? this::updateTime : () -> {
                });
    }

    private void openPayloadTleImportDialog(LaunchRecord launch) {
        if (liveAwarenessService == null || launch == null) {
            return;
        }
        Set<String> existingNames = new HashSet<>();
        Set<Integer> existingNoradIds = new HashSet<>();
        collectExistingSatelliteIdentifiers(satHash, existingNames, existingNoradIds);

        List<PayloadTleMatch> matches = liveAwarenessService.getMatchedTles(
                launch, existingNames, existingNoradIds);
        if (matches.isEmpty()) {
            JOptionPane.showMessageDialog(
                    this,
                    "No matching TLEs were found yet in the loaded catalogs for \"" + launch.getMissionName() + "\".",
                    "Payload TLE Import",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        PayloadTleImportDialog dialog = new PayloadTleImportDialog(this, launch, matches);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        if (!dialog.isConfirmed()) {
            return;
        }

        boolean updateExisting = dialog.isUpdateExistingEnabled();
        int changedCount = 0;
        for (PayloadTleMatch match : dialog.getSelectedMatches()) {
            if (match != null && match.tle() != null
                    && addOrUpdateSatelliteFromTleInternal(match.tle(), updateExisting, false)) {
                changedCount++;
            }
        }
        if (changedCount > 0) {
            updateTime();
            setStatusMessage("Imported/updated " + changedCount + " payload TLE(s) from " + launch.getMissionName());
        }
    }

    public static TimeZone resolveDisplayTimeZone(boolean localSelected, TimeZone localTz) {
        return (localSelected && localTz != null) ? localTz : TimeZone.getTimeZone("UTC");
    }

    public static void applyJumpToEpochMillis(
            Time currentJulianDate,
            long epochMillis,
            boolean realTimeActive,
            Runnable disableRealTimeMode,
            DoubleConsumer groundTrackResetter,
            Runnable clearPlayDirection,
            Runnable onUpdateTime) {
        if (currentJulianDate == null) {
            return;
        }
        if (realTimeActive && disableRealTimeMode != null) {
            disableRealTimeMode.run();
        }
        double prevJulDate = currentJulianDate.getJulianDate();
        currentJulianDate.setTimeInMillis(epochMillis);
        double timeDiffDays = Math.abs(currentJulianDate.getJulianDate() - prevJulDate);
        if (groundTrackResetter != null) {
            groundTrackResetter.accept(timeDiffDays);
        }
        if (clearPlayDirection != null) {
            clearPlayDirection.run();
        }
        if (onUpdateTime != null) {
            onUpdateTime.run();
        }
    }

    public static void centerMapsOn(
            Collection<J2DEarthPanel> twoDPanels,
            Collection<J2DPolarEarthPanel> polarPanels,
            Collection<J3DEarthPanel> threeDExtPanels,
            Collection<J3DEarthInternalPanel> threeDIntPanels,
            double latDeg,
            double lonDeg) {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg)) {
            return;
        }
        forEachPanel(twoDPanels, p -> p.centerOnLatLon(latDeg, lonDeg));
        forEachPanel(polarPanels, p -> p.centerOnLatLon(latDeg, lonDeg));
        forEachPanel(threeDExtPanels, p -> p.centerOnLatLon(latDeg, lonDeg));
        forEachPanel(threeDIntPanels, p -> p.centerOnLatLon(latDeg, lonDeg));
    }

    private static <T> void forEachPanel(Collection<T> panels, Consumer<T> action) {
        if (panels == null) {
            return;
        }
        for (T panel : panels) {
            if (panel != null) {
                action.accept(panel);
            }
        }
    }

    public static void collectExistingSatelliteIdentifiers(
            Map<String, AbstractSatellite> satHash,
            Set<String> existingNames,
            Set<Integer> existingNoradIds) {
        if (satHash == null || satHash.isEmpty()) {
            return;
        }
        for (AbstractSatellite sat : satHash.values()) {
            if (sat == null) {
                continue;
            }
            if (existingNames != null && sat.getName() != null && !sat.getName().isBlank()) {
                existingNames.add(sat.getName().trim());
            }
            if (existingNoradIds != null && sat instanceof SatelliteTleSGP4 sgp4) {
                int norad = PayloadTleMatcher.extractNoradId(sgp4.getTle());
                if (norad > 0) {
                    existingNoradIds.add(norad);
                }
            }
        }
    }

    public static boolean addOrUpdateSatelliteFromTle(
            Map<String, AbstractSatellite> satHash,
            TLE tle,
            boolean updateIfPresent,
            double julDate,
            Consumer<SatelliteTleSGP4> onNewSat,
            Runnable onAfterChange) {
        if (satHash == null || tle == null
                || tle.getLine1() == null || tle.getLine1().isBlank()
                || tle.getLine2() == null || tle.getLine2().isBlank()) {
            return false;
        }
        int noradId = PayloadTleMatcher.extractNoradId(tle);
        String satName = (tle.getSatName() != null && !tle.getSatName().isBlank())
                ? tle.getSatName()
                : (noradId > 0 ? "NORAD " + noradId : "");
        if (satName.isBlank()) {
            return false;
        }

        AbstractSatellite existing = findMatchingSatellite(satHash, satName, noradId);
        if (existing != null) {
            if (!updateIfPresent || !(existing instanceof SatelliteTleSGP4)) {
                return false;
            }
            TLE effectiveTle = Objects.equals(existing.getName(), tle.getSatName())
                    ? tle
                    : new TLE(existing.getName(), tle.getLine1(), tle.getLine2());
            existing.updateTleData(effectiveTle);
            existing.propogate2JulDate(julDate);
            if (onAfterChange != null) {
                onAfterChange.run();
            }
            return true;
        }

        try {
            SatelliteTleSGP4 created = new SatelliteTleSGP4(satName, tle.getLine1(), tle.getLine2());
            if (onNewSat != null) {
                onNewSat.accept(created);
            } else {
                satHash.put(created.getName(), created);
            }
            created.propogate2JulDate(julDate);
            if (onAfterChange != null) {
                onAfterChange.run();
            }
            return true;
        } catch (Exception e) {
            System.err.println("[JOreSatTrak] Error adding satellite from TLE (" + satName + "): " + e.getMessage());
            return false;
        }
    }

    private static AbstractSatellite findMatchingSatellite(
            Map<String, AbstractSatellite> satHash,
            String candidateName,
            int candidateNoradId) {
        AbstractSatellite exact = satHash.get(candidateName);
        if (exact != null) {
            return exact;
        }
        String normalizedCandidate = candidateName.trim();
        for (AbstractSatellite sat : satHash.values()) {
            if (sat == null) {
                continue;
            }
            String existingName = sat.getName();
            if (existingName != null && existingName.trim().equalsIgnoreCase(normalizedCandidate)) {
                return sat;
            }
        }
        if (candidateNoradId > 0) {
            for (AbstractSatellite sat : satHash.values()) {
                if (sat instanceof SatelliteTleSGP4 sgp4
                        && PayloadTleMatcher.extractNoradId(sgp4.getTle()) == candidateNoradId) {
                    return sat;
                }
            }
        }
        return null;
    }

    public static int getJavaMajorVersion() {
        String version = System.getProperty("java.version");
        if (version != null && version.startsWith("1.")) {
            version = version.substring(2, 3);
        } else if (version != null) {
            int dot = version.indexOf(".");
            if (dot != -1) {
                version = version.substring(0, dot);
            }
        }
        try {
            return Integer.parseInt(version);
        } catch (Exception e) {
            return 8;
        }
    }

}
